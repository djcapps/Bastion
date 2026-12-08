use anyhow::{bail, Result};
use std::net::UdpSocket;

/// Parse a MAC address in `AA:BB:CC:DD:EE:FF`, `AA-BB-CC-DD-EE-FF`, or `AABBCCDDEEFF` form.
pub fn parse_mac(mac: &str) -> Result<[u8; 6]> {
    let clean: String = mac
        .chars()
        .filter(|c| c.is_ascii_hexdigit())
        .collect();
    if clean.len() != 12 {
        bail!("Invalid MAC address: {}", mac);
    }
    let mut out = [0u8; 6];
    for i in 0..6 {
        out[i] = u8::from_str_radix(&clean[2 * i..2 * i + 2], 16)?;
    }
    Ok(out)
}

/// Build the 102-byte Wake-on-LAN magic packet (6x 0xFF + 16x MAC).
pub fn magic_packet(mac: [u8; 6]) -> [u8; 102] {
    let mut pkt = [0xFFu8; 102];
    for i in 0..16 {
        let start = 6 + i * 6;
        pkt[start..start + 6].copy_from_slice(&mac);
    }
    pkt
}

/// Broadcast a Wake-on-LAN magic packet on UDP port 9 (and optional explicit broadcast IP).
pub fn send_wol(mac_str: &str, broadcast_addr: Option<&str>) -> Result<()> {
    let mac = parse_mac(mac_str)?;
    let pkt = magic_packet(mac);
    let sock = UdpSocket::bind("0.0.0.0:0")?;
    sock.set_broadcast(true)?;
    let target = broadcast_addr.unwrap_or("255.255.255.255:9");
    sock.send_to(&pkt, target)?;
    if broadcast_addr.is_some() {
        let _ = sock.send_to(&pkt, "255.255.255.255:9");
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wol_packet_format() {
        let mac = parse_mac("B0:82:E2:AD:7E:39").unwrap();
        let pkt = magic_packet(mac);
        assert_eq!(&pkt[0..6], &[0xFF; 6]);
        assert_eq!(&pkt[6..12], &mac);
        assert_eq!(&pkt[96..102], &mac);
    }
}
