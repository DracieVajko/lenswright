# Security

Only the newest release gets fixes. In the app: **Settings → Updates**.

## Reporting a problem

Open a [GitHub issue](https://github.com/DracieVajko/lenswright-android/issues)
that says only "security problem, please contact me". Issues are public, so leave
the details for the private reply: app version, Android version, phone, the steps
and what happened. Never send access codes or private files. There is no bounty.

## How the app protects you

- **Server on port 8101.** Without an access code it listens on `127.0.0.1`, so
  only the phone reaches it. With a code (minimum length enforced, a random one
  can be generated) it accepts other devices, and every `/v1/*` call needs
  `Authorization: Bearer <code>`. `/health` is open; it shows
  the state of the server and the names of models, no files or codes.
- **Web pages** are refused by `Origin` and `Host` unless you list their address.
- **Separate codes.** The phone's code is never sent to the PC, and the PC's code
  goes only to that PC. The Hugging Face code goes only to huggingface.co.
- **Updates** come from this repository over HTTPS. The app checks the SHA-256,
  the package name, that the version is newer and that the certificate equals its
  own. Android then checks the certificate again.
- **Models and engines** are checked against a pinned SHA-256 where the source
  provides a fixed file. Archives cannot write outside their folder.
- **Only the main screen** can be opened by other apps. Sharing hands over one file.
- Backup and device transfer are off, because the settings hold access codes. Codes are
  removed from the diagnostic log.

## Risks you should know

- **Other apps in the phone** can use the server without a code, because Android
  lets every app with internet access reach `127.0.0.1`. Set a code to prevent it.
- **The connection is not encrypted** (HTTP). Someone on the same network can read
  the data and the code. Use a home network or a VPN such as Tailscale, and never
  forward port 8101 to the internet.
- **Access codes are stored in the app's private storage**, protected by Android but
  not encrypted separately. A rooted phone can read them.
- **Models added by your own link** have no known checksum. Add only sources you trust.
- **An online AI service**, if you set one up, receives the transcripts you choose to edit.
