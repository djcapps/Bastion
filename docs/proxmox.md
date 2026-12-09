# View a Proxmox cluster from Android

Bastion 1.1 can show a cluster's VMs and LXC containers through one paired Linux server. That server can be a separate box such as a NAS. It needs network access to one Proxmox VE node on HTTPS port 8006. The phone only needs to reach the Bastion agent.

## Pair a headless server

1. From another computer, open an SSH session to the server. Use the Linux account that will run the agent. A shell opened from Bastion runs with that account's permissions.
2. In the directory containing the extracted binary, run `./bastion-agent serve --pair --no-browser`. Leave it running and scan the QR code displayed in the SSH terminal. On Android, use **Pair workstation** then **Scan QR code**. You can also paste the printed pairing URI into the app.
3. If the agent is already running as a service, run `bastion-agent pair` under the same account and with the same data directory. This prints a new one-time code. It does not require a second service. The phone connects to TCP port 9842 by default.

If you normally SSH into the server using a different account from the running service, you can open the service's pairing page on your own computer. Run `ssh -N -L 19845:127.0.0.1:9845 user@server`, leave the SSH session open, and visit `http://127.0.0.1:19845` on that computer. Scan the displayed code with the phone.

For unattended use with the standard Linux installer, `./bastion-agent install` registers a systemd user service. Check it with `systemctl --user is-active bastion-agent`. To start a user service at boot on a headless machine, an administrator can enable lingering for that service account. Keep the agent's data directory when updating.

## Connect the agent to Proxmox

1. In Proxmox, create a dedicated API user and a privilege-separated API token. Grant **Sys.Audit** and **VM.Audit** at `/` with propagation to both the user and the token to list all nodes and guests. Narrow the ACL paths if the phone should see a subset. [Proxmox access control](https://github.com/proxmox/pve-docs/blob/master/pveum.adoc)
2. On the Bastion server, save the token's secret in a file readable only by the service account and its administrator. For a Proxmox-managed certificate, copy the cluster's public CA certificate (`/etc/pve/pve-root-ca.pem`) from a trusted node. Choose a node hostname or IP covered by its TLS certificate.
3. Create `proxmox.json` in the agent's data directory. The default is `~/.bastion` for the service account. Set `BASTION_DATA_DIR` if the service uses another location. Relative paths in the file resolve against that directory.

```json
{
  "name": "My cluster",
  "url": "https://pve.example.net:8006",
  "token_id": "bastion-viewer@pve!inventory",
  "token_secret_file": "proxmox.token",
  "ca_file": "pve-root-ca.pem"
}
```

Use an HTTPS origin for `url`. Omit `ca_file` if the server certificate is already trusted by the agent. The agent reads the current inventory using `GET /api2/json/cluster/resources` and refreshes it about every 20 seconds while a phone is connected. TLS and API credentials stay on the agent.

## Open the guest list

Select the paired server in Bastion and tap the cluster name. Guests are grouped by node and identified by VMID, name, type, and status. A migrating guest appears under its new node on the next successful refresh. An unavailable cluster and an empty cluster have distinct states.

If the cluster card is missing, check the agent version, the app version, and the service account's data directory. If the card reports an error, check the node's HTTPS address, CA file, and token permissions. If only some guests appear, check the ACL paths and propagation on both the API user and its token.
