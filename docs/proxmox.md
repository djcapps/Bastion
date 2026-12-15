# View a Proxmox cluster from Android

I run the Bastion agent on my headless P920. It's outside my three-node Proxmox cluster, but I can see all the VMs and LXC containers from my Fold through that one pairing.

For your own cluster, use the 1.2.0 source build on the phone and the server. A NAS or any other Linux box that can reach one Proxmox VE node on HTTPS port 8006 will do. Your phone connects to the agent on TCP port 9842 by default.

## Pair a headless server

If you've already paired this server, skip to [Connect the agent to Proxmox](#connect-the-agent-to-proxmox).

For a first run, SSH into the server as the Linux user who will run the agent. Shells you open from your phone have that user's permissions. Start the agent from the directory where you extracted it.

```sh
./bastion-agent serve --pair --no-browser
```

Leave the agent running. On the phone, tap **Pair workstation** and **Scan QR code**. Scan the code in your computer's SSH window, or paste the pairing URI into the app. A 1.2.0 code works once and expires after ten minutes. The pairing remains active after the code expires.

If the agent already runs as a service, use `bastion-agent pair` under its account with its usual data directory to get a fresh code. To use the dashboard, open the private `portal-9842.txt` file in the agent data directory as its owner. The filename uses the agent port. Forward the HTTP port shown in that file, normally 9845.

```sh
ssh -N -L 19845:127.0.0.1:9845 user@server
```

Leave that window open. In a private copy of the URL from the file, change only the HTTP port to 19845. Keep the part after `#` intact. Open it on your computer, choose **New code** or **Pair another phone**, and scan with the phone. Each agent restart replaces the private dashboard link. Never post it in logs or messages. Once it's paired, you can close the tunnel. The phone connects directly to the agent.

For a permanent install, run `./bastion-agent install` as the service user and check `systemctl --user is-active bastion-agent`. Enable systemd lingering for that user if you want the service to start at boot and keep running after logout. Keep the agent's data directory when you update it.

## Connect the agent to Proxmox

1. In Proxmox, create a dedicated API user and a token with privilege separation enabled. To see all nodes and guests, grant **Sys.Audit** and **VM.Audit** to both the user and the token on `/` with propagation enabled. Use narrower ACL paths if you only want to show some guests. [Proxmox access control](https://github.com/proxmox/pve-docs/blob/master/pveum.adoc)
2. Save the token secret on the Bastion server where only the service account and its administrator can read it. If Proxmox issued the node's TLS certificate, copy the public CA certificate (`/etc/pve/pve-root-ca.pem`) from a trusted node. Use a node hostname or IP covered by its certificate.
3. Put `proxmox.json` in the agent's data directory. That's `~/.bastion` for the service user unless you've set `BASTION_DATA_DIR`. File paths in the config can be relative to this directory.

```json
{
  "name": "My cluster",
  "url": "https://pve.example.net:8006",
  "token_id": "bastion-viewer@pve!inventory",
  "token_secret_file": "proxmox.token",
  "ca_file": "pve-root-ca.pem"
}
```

Give `url` the node's HTTPS address and port. The agent adds `/api2/json/cluster/resources` itself. You can omit `ca_file` if the agent already trusts the certificate. The agent keeps the token on the server and fetches the inventory about every 20 seconds while a phone is connected.

## Open the guest list

Open the paired server on your phone and tap **View guests**. Under each node you'll see the guest names, IDs, and whether each VM or container is running. After a guest migrates, look under the new node on the next refresh.

If the card is missing, check that both the app and agent are on 1.1 and that the service user can read `proxmox.json` in its data directory. **Inventory unavailable** means the agent couldn't get a usable node list. Check the HTTPS address, CA file, and token permissions. If you can see the nodes but guests are missing, check the ACL paths and propagation on both the user and the token.
