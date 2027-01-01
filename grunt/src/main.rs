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
    // Argument handling first, and it must exit rather than fall through.
    //
    // There was none before this, so `grunt --help` started the daemon and ran
    // forever. That is bad enough on its own, but it also broke the installer's
    // verification step, which runs the binary to check it works: the check hung
    // until its timeout and then reported the binary as broken, on every
    // machine, including working ones.
    if let Err(e) = parse_args(std::env::args().skip(1)).map(dispatch) {
        eprintln!("grunt: {e}");
        eprintln!("try `grunt --help`");
        process::exit(2);
    }

    if let Err(e) = run() {
        eprintln!("grunt: {e}");
        process::exit(1);
    }
}

/// What the command line asked for.
enum Invocation {
    /// Start the daemon. The default.
    Run,
    /// Print help and exit.
    Help,
    /// Print the version and exit.
    Version,
}

const HELP: &str = "\
grunt — a virtual FIDO2 security key that relays to your phone

Usage:
  grunt [options]

The daemon registers a virtual FIDO2 HID device and forwards CTAP2 to gruntd on
your phone. Run it in the foreground to see what happens, or as a service.

Options:
  -h, --help       print this and exit
  -V, --version    print the version and exit

Environment:
  GRUNT_PHONE_ENDPOINT   the phone's address, e.g. http://100.x.y.z:50051.
                         Unset or empty runs a local stub that answers only
                         getInfo, which is useful for checking the device is
                         visible but cannot sign anything.

Setup, if this is a fresh machine:
  sudo ./setup-udev.sh      grant access to /dev/uhid
  ./probe-discovery.sh      check that libfido2 can see the device

More: https://github.com/TanmayArya-1p/grunt
";

fn parse_args(args: impl Iterator<Item = String>) -> Result<Invocation, String> {
    // Every argument is validated before any of them is acted on.
    //
    // This is why the loop does not return early on `--help`. `grunt --help
    // --bogus` should tell the user about the typo, not print help and hide it:
    // the flag they misspelled is the one they were trying to use.
    let mut help = false;
    let mut version = false;

    for arg in args {
        match arg.as_str() {
            "-h" | "--help" => help = true,
            "-V" | "--version" => version = true,
            // Rejected rather than ignored. Silently starting when the user
            // asked for something else is how a typo becomes a mystery.
            other => return Err(format!("unrecognised argument: {other}")),
        }
    }

    // Help wins over version. `--help --version` printing a version number is
    // technically defensible and practically annoying, and help is what a
    // person reaching for both is actually after.
    Ok(match (help, version) {
        (true, _) => Invocation::Help,
        (false, true) => Invocation::Version,
        (false, false) => Invocation::Run,
    })
}

/// Act on the parsed invocation, exiting for the terminal ones.
///
/// Split from [parse_args] so the decision is a pure function the tests can
/// call. Exiting inside the parser would make every case untestable without
/// spawning a subprocess.
fn dispatch(invocation: Invocation) {
    match invocation {
        Invocation::Help => {
            print!("{HELP}");
            process::exit(0);
        }
        Invocation::Version => {
            println!("grunt {}", env!("CARGO_PKG_VERSION"));
            process::exit(0);
        }
        Invocation::Run => {}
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

#[cfg(test)]
mod cli_tests {
    use super::*;

    fn args(list: &[&str]) -> std::vec::IntoIter<String> {
        list.iter()
            .map(|s| s.to_string())
            .collect::<Vec<_>>()
            .into_iter()
    }

    fn is_run(r: &Result<Invocation, String>) -> bool {
        matches!(r, Ok(Invocation::Run))
    }

    #[test]
    fn no_arguments_is_the_daemon() {
        // The common case, and the one that must never print help and exit:
        // a service manager starts this with no arguments.
        assert!(is_run(&parse_args(args(&[]))));
    }

    #[test]
    fn help_is_recognised_in_both_spellings() {
        assert!(matches!(
            parse_args(args(&["--help"])),
            Ok(Invocation::Help)
        ));
        assert!(matches!(parse_args(args(&["-h"])), Ok(Invocation::Help)));
    }

    #[test]
    fn version_is_recognised_in_both_spellings() {
        assert!(matches!(
            parse_args(args(&["--version"])),
            Ok(Invocation::Version)
        ));
        assert!(matches!(parse_args(args(&["-V"])), Ok(Invocation::Version)));
    }

    #[test]
    fn an_unknown_flag_is_an_error_not_a_daemon_start() {
        // Silently starting when the user asked for something else turns a typo
        // into a mystery, and the daemon grabs /dev/uhid on the way.
        assert!(parse_args(args(&["--nonsense"])).is_err());
        assert!(parse_args(args(&["nonsense"])).is_err());
        assert!(parse_args(args(&["-x"])).is_err());
    }

    #[test]
    fn help_beats_run_when_both_could_apply() {
        // `grunt --help` must print help rather than starting, so the terminal
        // invocation wins regardless of order.
        assert!(matches!(
            parse_args(args(&["--help", "--version"])),
            Ok(Invocation::Help)
        ));
    }

    #[test]
    fn an_unknown_flag_is_rejected_even_alongside_a_known_one() {
        assert!(parse_args(args(&["--help", "--bogus"])).is_err());
    }

    #[test]
    fn the_help_text_names_the_endpoint_variable() {
        // The one piece of configuration, and the thing a user who skips the
        // README most needs to find. A help text that omits it sends them to the
        // source.
        assert!(HELP.contains("GRUNT_PHONE_ENDPOINT"));
        assert!(HELP.contains("--help"));
    }
}
