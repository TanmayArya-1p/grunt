//! grunt — register a virtual FIDO2 HID device and relay CTAP2 to the phone.
//!
//! Replaces the original hand-rolled `/dev/uhid` + report-descriptor code:
//! `soft-fido2-transport` already implements the UHID device and the CTAPHID
//! framing, channel allocation and keepalives. What is ours is the command
//! handler, which forwards CBOR to `gruntd` instead of answering locally.
//!
//! The phone transport is chosen at startup: [`StubPhone`] by default (the
//! device works with no phone present), or `GrpcPhone` when
//! `GRUNT_PHONE_ENDPOINT` is set to a `gruntd` endpoint.
//!
//! Deliberately ignorant, per `ARCHITECTURE.md`: no keys, no CBOR parsing, no
//! policy decisions.

use std::process;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex};

use grunt::phone::{Phone, Protocol, StubPhone};
use grunt::{DEVICE_NAME, PRODUCT_ID, VENDOR_ID};

use soft_fido2_transport::ctaphid::Cmd;
use soft_fido2_transport::handler::CommandHandler;
use soft_fido2_transport::uhid::UhidDevice;

/// Bridges CTAPHID command dispatch to the phone side.
///
/// The crate hands us the command and its reassembled payload, but not the
/// channel id, so the caller records the current CTAPHID CID here as packets
/// arrive. grunt holds one transaction at a time, so a single slot is enough;
/// if that stops being true this becomes a map keyed by CID.
struct PhoneHandler<P: Phone> {
    phone: Arc<Mutex<P>>,
    cid: Arc<AtomicU32>,
}

impl<P: Phone> PhoneHandler<P> {
    fn new(phone: Arc<Mutex<P>>, cid: Arc<AtomicU32>) -> Self {
        Self { phone, cid }
    }
}

impl<P: Phone> CommandHandler for PhoneHandler<P> {
    fn handle_command(&mut self, cmd: Cmd, data: &[u8]) -> soft_fido2_transport::Result<Vec<u8>> {
        // The CTAPHID command byte names the framing of the payload, and the
        // two are not interchangeable:
        //
        //   Cbor (0x10)  CTAP2, CBOR-encoded. What libfido2, Chrome, ssh and
        //                pam_u2f use, because our device advertises
        //                FIDO_CAP_CBOR in its INIT response.
        //   Msg  (0x03)  A raw CTAP1/U2F APDU. Nothing we ship implements this.
        //
        // grunt treats both as opaque and forwards them, but it now says which
        // is which, so the phone can refuse CTAP1 with a proper U2F status word
        // instead of parsing an APDU as CBOR and returning a confusing error.
        // See docs/U2F-ARCHITECTURE.md.
        let protocol = match cmd {
            Cmd::Cbor => Protocol::Ctap2,
            Cmd::Msg => Protocol::Ctap1,
            other => {
                return Err(soft_fido2_transport::Error::Other(format!(
                    "grunt does not handle CTAPHID command {other:?}"
                )))
            }
        };

        let cid = u64::from(self.cid.load(Ordering::Relaxed));

        let mut phone = self
            .phone
            .lock()
            .map_err(|_| soft_fido2_transport::Error::Other("phone mutex poisoned".into()))?;

        phone
            .transact(cid, protocol, data)
            .map_err(|e| soft_fido2_transport::Error::Other(format!("phone: {e}")))
    }
}

/// Environment variable that switches the phone transport from the local stub
/// to a real `gruntd` over gRPC. Unset means `StubPhone`, byte for byte.
const PHONE_ENDPOINT_ENV: &str = "GRUNT_PHONE_ENDPOINT";

fn main() {
    if let Err(e) = run() {
        eprintln!("grunt: {e}");
        process::exit(1);
    }
}

fn run() -> Result<(), Box<dyn std::error::Error>> {
    // Transport selection comes first, so a misconfigured endpoint fails before
    // anything is registered with the kernel. `StubPhone` and `GrpcPhone` are
    // different concrete types and `PhoneHandler` is generic, so the loop is
    // instantiated once per arm rather than boxed.
    let endpoint = std::env::var(PHONE_ENDPOINT_ENV)
        .ok()
        .filter(|e| !e.is_empty());

    let grpc = match endpoint {
        Some(endpoint) => {
            let phone = grunt::grpc_phone::GrpcPhone::new(&endpoint).map_err(|e| {
                format!("{PHONE_ENDPOINT_ENV}={endpoint}: could not build the phone client: {e}")
            })?;
            println!("grunt: phone transport: gRPC -> {endpoint}");
            Some(phone)
        }
        None => {
            println!("grunt: phone transport: stub (set {PHONE_ENDPOINT_ENV} to use a real phone)");
            None
        }
    };

    println!(
        "grunt: registering virtual FIDO HID device \"{DEVICE_NAME}\" \
         (vid={VENDOR_ID:#06x} pid={PRODUCT_ID:#06x})"
    );

    // The IDs are an interface: they must match udev/90-grunt.rules, which
    // matches KERNELS=="0003:1209:F1D0.*". soft-fido2-transport defaults to
    // 0x15d9/0x0a37, so we override them explicitly.
    let device = UhidDevice::create_fido_device_with_ids(
        Some(DEVICE_NAME),
        Some(VENDOR_ID),
        Some(PRODUCT_ID),
        None,
    )
    .map_err(|e| format!("could not create the virtual HID device: {e}"))?;

    println!("grunt: device started, waiting for CTAPHID traffic");

    match grpc {
        Some(phone) => serve(device, phone),
        None => {
            println!("grunt: phone side is a stub for now — only getInfo is answered");
            serve(device, StubPhone::new())
        }
    }
}

/// Runs the CTAPHID read/dispatch loop until the device goes away.
fn serve<P: Phone>(device: UhidDevice, phone: P) -> Result<(), Box<dyn std::error::Error>> {
    let cid = Arc::new(AtomicU32::new(0));
    let mut ctaphid = soft_fido2_transport::CtapHidHandler::new(PhoneHandler::new(
        Arc::new(Mutex::new(phone)),
        Arc::clone(&cid),
    ));

    let mut packet = [0u8; 64];
    loop {
        let n = match device.read_packet(&mut packet) {
            Ok(Some(n)) => n,
            Ok(None) => {
                // read_packet polls; yield instead of spinning.
                std::thread::sleep(std::time::Duration::from_millis(10));
                continue;
            }
            Err(e) => return Err(format!("reading from the HID device: {e}").into()),
        };
        if n != 64 {
            continue;
        }

        let incoming = soft_fido2_transport::Packet::from_bytes(packet);
        cid.store(incoming.cid(), Ordering::Relaxed);

        // Keepalives keep OpenSSH/Chrome from timing out while the phone
        // prompt is open.
        let responses = ctaphid.process_packet_with_keepalive(incoming, |keepalive| {
            device.write_packet(keepalive.as_bytes())
        })?;

        for out in responses {
            device.write_packet(out.as_bytes())?;
        }
    }
}
