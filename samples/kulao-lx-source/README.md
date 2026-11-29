# 裤佬 SVIP LX playback source

This is a pinned LX compatibility source packaged in the project's `.meisource` container. It exposes playback only; the host performs cross-platform search/matching, checks the returned stream, and applies its normal `NO_STORE` policy.

The source is copied unchanged from Veil Music's `lx-01-kulao.js` (v3.0.0). Its script header credits 裤佬、安妮、星海. The source declares wy/tx/kw/kg/mg and calls community-operated API backends; those backends and returned audio CDNs can stop working or require additional domain approval. One legacy Kuwo endpoint is written as HTTP; the host's compatibility transport upgrades port-80 HTTP to HTTPS, so that branch depends on the endpoint supporting HTTPS.

No user login, cookie, membership, or private account configuration is used by this script. Its optional ChKSz key and Kuwo decrypt-proxy settings are blank in the upstream source, so those optional paths are unavailable unless the upstream source is changed. The host's global automatic fallback setting and source order are deliberately not modified by the bundler.

Build/copy the archive with `python3 package.py`. The generated archive is copied to `app/src/main/assets/music-sources/kulao-lx.meisource` for the pinned first-install provisioner. The source keeps its LX compatibility manifest because that is what activates the host's existing matching and complete-stream validation path.

See [NOTICE](NOTICE) for upstream attribution and licensing caveat.
