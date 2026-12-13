# Remote Huddle invites

Run `wrangler deploy` from this directory with the intended Cloudflare account selected.
Run `node check.mjs https://your-worker.workers.dev` to test the deployed service.
The test uses an isolated temporary invite. It closes the invite when it finishes.

If you change the public address, update the Android manifest and `RemoteInvite.SITE`.
The Android App Links file in the Worker must match the app package and signing certificate.

## Relay access

Direct WebRTC connections use Cloudflare STUN without a key.
If WebRTC cannot connect, the Durable Object pairs two WebSockets for voice and controls and two more for files.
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
