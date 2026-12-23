// Connections: what NetworkManager's `nmcli` prints, read into rows. No GTK or GLib: node tests it.

/** One switch: what it is, whether it is on, and why it cannot be switched (null when it can). */
export interface Connection {id: string; title: string; icon: string; on: boolean; reason: string | null}

/** `nmcli -t -f WIFI-HW,WIFI radio`: "missing" as the first word means that there is no adapter. */
export function parseWifi(out: string): Connection {
    const [hardware = '', radio = ''] = out.trim().split(':');
    const reason = hardware === 'missing' ? 'This computer has no Wi-Fi adapter' : hardware === 'disabled' ? 'Switched off by a key or a switch of the computer' : radio ? null : 'NetworkManager did not answer';
    return {id: 'wifi', title: 'Wi-Fi', icon: 'network-wireless-symbolic', on: reason === null && radio === 'enabled', reason};
}

/** `nmcli -t -f UUID,TYPE,ACTIVE,NAME connection show`: a switch for each VPN and WireGuard connection. */
export function parseVpns(out: string): Connection[] {
    return out.split('\n').map(line => /^([0-9a-f-]+):(?:vpn|wireguard):(yes|no):(.*)$/.exec(line)).filter(m => m !== null)
        .map(m => ({id: `vpn:${m[1]}`, title: m[3].replace(/\\(.)/g, '$1'), icon: 'network-vpn-symbolic', on: m[2] === 'yes', reason: null}));
}
