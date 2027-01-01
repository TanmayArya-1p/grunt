# site

The project website: one page, no build step, no external requests.

```
python3 -m http.server 8000
# then open http://localhost:8000
```

It also works opened directly as a file.

## Not deployed

This is **not** published to GitHub Pages, and there is no workflow that
deploys it. The page lives here as a source artefact and is served however the
project decides to serve it.

If you are adding a deployment workflow, that is a decision for the maintainer
rather than a missing piece — ask before adding one.
