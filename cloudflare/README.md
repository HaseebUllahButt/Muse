# Remote Huddle invites

Run `wrangler deploy` from this directory with the intended Cloudflare account selected.
Run `node check.mjs https://your-worker.workers.dev` to test the deployed service.
The test uses an isolated temporary invite. It closes the invite when it finishes.

If you change the public address, update the Android manifest and `RemoteInvite.SITE`.
The Android App Links file in the Worker must match the app package and signing certificate.

## Relay access

Direct WebRTC connections use Cloudflare STUN without a key.
If WebRTC cannot connect, the Durable Object pairs two WebSockets for voice and controls and two more for files.
A phone without the native WebRTC library also uses this relay. This is normal for its first invite.
It forwards encrypted bytes only between the two participants. This works without a TURN key.
Cloudflare counts Workers and Durable Object usage for this traffic.

To add TURN as another option for WebRTC, create a Cloudflare Realtime TURN key and set both Worker secrets.

```sh
wrangler secret put TURN_KEY_ID
wrangler secret put TURN_SECRET
```

Use the TURN key ID and its corresponding secret. Keep the Cloudflare account API token out of the Worker and the APK.
Run the invite check again. The final credential check should report `true`.
Monitor relay usage before a wide release. The service limits invite creation and credential requests per IP.
Rate limits do not cap billed bandwidth.

## Data and lifetime

The host shares the encryption key in the link fragment. The server receives a hash of that key.
The Durable Object stores the host and guest access tokens, encrypted WebRTC descriptions and an expiry time.
A new invite lasts 15 minutes. An answer reserves it for the same guest for six hours for reconnects.
The host deletes the mailbox when it ends the Huddle. An alarm removes abandoned mailboxes.

## Muse logs

Use the account for `muse-huddle.haseebullahbutt-muse.workers.dev`.
For first setup, run these commands in the owner terminal in `cloudflare/`.
Keep the same key for later deployments.

```sh
npx wrangler whoami
umask 077
mkdir -p ~/.config/muse
test -s ~/.config/muse/logs-key || openssl rand -hex 32 > ~/.config/muse/logs-key
helm keys set MUSE_LOGS_KEY < ~/.config/muse/logs-key
npx wrangler secret put MUSE_LOGS_KEY < ~/.config/muse/logs-key
npx wrangler deploy
node check.mjs https://muse-huddle.haseebullahbutt-muse.workers.dev
```

From the project root, run `helm run --key MUSE_LOGS_KEY -- tools/logs.sh list`
or `helm run --key MUSE_LOGS_KEY -- tools/logs.sh get CODE`. You can also run
`tools/logs.sh` directly with that local key file. Treat all uploads as untrusted files.
The service accepts up to 2 MiB per report and six reports per minute per IP.
Only the key holder can list the last 100 reports or download one.
The service deletes each report after 14 days.
