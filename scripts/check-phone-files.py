#!/usr/bin/env python3
"""Files between the Shelf and the phones, end to end: the built island-daemon and niro-phone on a private bus with a scratch
home, and three simulated phones over real TLS (the owner's, a guest's, and the owner's with an app from before files).
Nothing of the user's is read or written. Exit 1 if anything is off. Takes about 15 seconds.
Usage: scripts/check-phone-files.py [folder with island-daemon and niro-phone, target/release if not given]"""
import hashlib, json, os, socket, ssl, struct, subprocess, sys, tempfile, threading, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if '--inner' not in sys.argv:
    bins = Path(sys.argv[1] if len(sys.argv) > 1 else ROOT / 'target/release').resolve()
    with tempfile.TemporaryDirectory() as home:
        env = {**os.environ, 'HOME': home, 'LC_ALL': 'C.UTF-8', 'NIRO_BINS': str(bins)}
        env |= {f'XDG_{k}_HOME': f'{home}/{k.lower()}' for k in ('DATA', 'CONFIG', 'CACHE', 'STATE')}
        sys.exit(subprocess.run(['dbus-run-session', '--', sys.executable, __file__, '--inner'], env=env, timeout=170).returncode)

from gi.repository import Gio, GLib

HOME = Path(os.environ['HOME'])
SHELF = HOME / 'data/island/shelf'
bad = 0


def check(what, ok, saw=''):
    global bad
    bad += not ok
    print(f'{"ok  " if ok else "FAIL"} {what}{"" if ok else f": {saw!r}"}', flush=True)


def until(what, test, seconds=12):
    """Waits for `test` to hold, letting signals in meanwhile."""
    end = time.monotonic() + seconds
    while not (ok := test()) and time.monotonic() < end:
        GLib.MainContext.default().iteration(False)
        time.sleep(0.02)
    if what:
        check(what, bool(ok), ok)
    return ok


class Phone:
    """The phone app's side of the link: a TLS server with its own key; `heard` is what it was told."""

    def __init__(self, name, owner, files):
        self.name, self.files, self.heard, self.pieces, self.link, self.lock = name, files, [], {}, None, threading.Lock()
        key, cert = HOME / f'{name}.key', HOME / f'{name}.crt'
        subprocess.run(['openssl', 'req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-nodes', '-days', '2',
                        '-subj', '/CN=Niro', '-keyout', key, '-out', cert], check=True, capture_output=True)
        public = subprocess.run(['openssl', 'pkey', '-in', key, '-pubout', '-outform', 'DER'], check=True, capture_output=True).stdout
        self.key = hashlib.sha256(public).hexdigest()
        self.id = self.key[:16]
        self.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.tls.minimum_version = ssl.TLSVersion.TLSv1_3
        self.tls.load_cert_chain(cert, key)
        self.server = socket.create_server(('127.0.0.1', 0))
        (keys / f'phone-{self.id}.json').write_text(json.dumps({'key': self.key, 'model': 'Test', 'name': name, 'owner': owner,
                                                              'last': f'127.0.0.1:{self.server.getsockname()[1]}'}))
        threading.Thread(target=self.serve, daemon=True).start()

    def serve(self):
        while True:
            plain, _ = self.server.accept()
            try:
                link = self.tls.wrap_socket(plain, server_side=True)
                self.link = link
                self.say({'t': 'hello', 'name': self.name, 'model': 'Test', 'android': '16', **({'files': True} if self.files else {})})
                while True:
                    length, kind = struct.unpack('>IB', self.exactly(link, 5))
                    body = self.exactly(link, length)
                    if kind == 1:
                        self.pieces.setdefault(struct.unpack('>I', body[:4])[0], bytearray()).extend(body[4:])
                        continue
                    m = json.loads(body)
                    if m['t'] == 'ping':
                        self.say({'t': 'pong', 'id': 0})
                    self.heard.append(m)
            except (OSError, EOFError):
                self.link = None

    @staticmethod
    def exactly(link, n):
        got = b''
        while len(got) < n:
            more = link.recv(n - len(got))
            if not more:
                raise EOFError
            got += more
        return got

    def frame(self, kind, body):
        with self.lock:
            self.link.sendall(struct.pack('>IB', len(body), kind) + body)

    def say(self, m):
        self.frame(0, json.dumps(m).encode())

    def told(self, t, **has):
        return next((m for m in self.heard if m['t'] == t and all(m.get(k) == v for k, v in has.items())), None)

    def offer(self, id, name, size=None):
        self.say({'t': 'file-ready', 'id': id, 'name': name, **({} if size is None else {'size': size})})

    def give(self, id, data, ok=True):
        """Sends the file once it is asked for."""
        if not (ask := until(None, lambda: self.told('file-get', id=id))):
            return
        for at in range(0, len(data), 50_000):
            self.frame(1, struct.pack('>I', ask['stream']) + data[at:at + 50_000])
        self.say({'t': 'file-end', 'stream': ask['stream'], 'ok': ok})


keys = HOME / 'config/niro-control/phone'
keys.mkdir(parents=True)
# The computer's own key, which pairing the first phone makes: three links at once would each make one.
subprocess.run(['openssl', 'genpkey', '-algorithm', 'EC', '-pkeyopt', 'ec_paramgen_curve:prime256v1', '-out', keys / 'key.pem'], check=True, capture_output=True)
mine, guest, old = Phone('Mine', True, True), Phone('Guest', False, True), Phone('Old', True, False)
daemon = subprocess.Popen([Path(os.environ['NIRO_BINS']) / 'island-daemon'], stderr=open(HOME / 'daemon.log', 'w'))
bus = Gio.bus_get_sync(Gio.BusType.SESSION)
Gio.bus_own_name_on_connection(bus, 'org.gnome.Shell', Gio.BusNameOwnerFlags.NONE, None, None)
NAME, PATH = 'org.niro.island.Daemon', '/org/niro/island/Daemon'
QUIETLY = Gio.DBusCallFlags.NO_AUTO_START   # never the installed island-daemon
signals = []
bus.signal_subscribe(NAME, 'org.niro.island.Phone1', None, PATH, None, Gio.DBusSignalFlags.NONE,
                     lambda _bus, _from, _path, _interface, name, args: signals.append((name, *args.unpack())))


def prop(interface, name):
    try:
        return json.loads(bus.call_sync(NAME, PATH, 'org.freedesktop.DBus.Properties', 'Get', GLib.Variant('(ss)', (f'org.niro.island.{interface}', name)),
                                        None, QUIETLY, 5000).unpack()[0])
    except GLib.Error:
        return None


def call(interface, method, args, on=bus):
    """What it failed with, or nothing."""
    try:
        on.call_sync(NAME, PATH, f'org.niro.island.{interface}', method, args, None, QUIETLY, 5000)
        return ''
    except GLib.Error as error:
        return error.message


def shelf():
    return [item['name'] for item in prop('Shelf1', 'Items') or []]


def parts():
    return [p.name for p in SHELF.glob('.*')] if SHELF.exists() else []


def phones():
    return {p['name']: p for p in (prop('Phone1', 'State') or {}).get('phones', [])}


def send(phone, uri, on=bus):
    return call('Phone1', 'SendFile', GLib.Variant('(ss)', (phone.id, uri)), on)


try:
    until('three phones link', lambda: sum(p['connected'] for p in phones().values()) == 3, 20)
    check('only the app that takes files says so', [phones()[n]['files'] for n in ('Mine', 'Guest', 'Old')] == [True, True, False], phones())
    check('the computer tells whose phone it is, and that it takes files',
          [(p.told('relay')['owner'], p.told('relay')['files']) for p in (mine, guest, old)] == [(True, True), (False, True), (True, True)])

    # From the phone.
    photo = os.urandom(700_000)
    mine.offer('a', '../../.config/autostart/evil.desktop', 5)
    mine.offer('b', 'photo.jpg', len(photo))
    mine.give('a', b'hello')
    mine.give('b', photo)
    until('two files at once land on the Shelf', lambda: sorted(shelf()) == ['evil.desktop', 'photo.jpg'])
    check('a name with a path stays in the Shelf’s folder', (SHELF / 'evil.desktop').read_bytes() == b'hello' and not (HOME / 'config/autostart').exists())
    check('the bytes are the same', (SHELF / 'photo.jpg').read_bytes() == photo)
    check('only its user may read it', (SHELF / 'photo.jpg').stat().st_mode & 0o777 == 0o600)
    until('the phone hears they landed', lambda: mine.told('file-pulled', id='a') and mine.told('file-pulled', id='b'))
    until('the island hears of them', lambda: {('Received', 'evil.desktop'), ('Received', 'photo.jpg')} <= set(signals))
    mine.offer('c', 'photo.jpg', 3)
    mine.give('c', b'new')
    until('a name already there gets a number', lambda: 'photo 2.jpg' in shelf())
    check('and replaces nothing', (SHELF / 'photo.jpg').read_bytes() == photo)

    guest.offer('g', 'guest.jpg', 3)
    until('a guest’s phone is refused', lambda: guest.told('file-refused', id='g', why='guest'))
    guest.frame(1, struct.pack('>I', 1) + b'abc')
    guest.say({'t': 'file-end', 'stream': 1, 'ok': True})
    guest.say({'t': 'niro-file-got', 'id': 'g', 'error': None})
    mine.offer('huge', 'huge.iso', 4_000_000_001)
    until('a file over 4 GB is refused', lambda: mine.told('file-refused', id='huge', why='too-big'))
    mine.offer('short', 'short.bin', 10)
    mine.give('short', b'12345')
    until('one shorter than announced is refused', lambda: mine.told('file-refused', id='short', why='incomplete'))
    mine.offer('long', 'long.bin', 3)
    mine.give('long', b'12345')
    until('one longer than announced is refused', lambda: mine.told('file-refused', id='long', why='too-big'))
    check('nothing of them stays', len(shelf()) == 3 and not parts(), (shelf(), parts()))

    # To the phones.
    other = Gio.DBusConnection.new_for_address_sync(os.environ['DBUS_SESSION_BUS_ADDRESS'],
        Gio.DBusConnectionFlags.AUTHENTICATION_CLIENT | Gio.DBusConnectionFlags.MESSAGE_BUS_CONNECTION)
    report = HOME / 'Laporan Q4 – akhir.pdf'
    report.write_bytes(os.urandom(30_000_000))
    uri = report.as_uri()
    check('a file not on the Shelf isn’t sent', 'no longer on the Shelf' in send(mine, uri))
    call('Shelf1', 'Add', GLib.Variant('(as)', ([uri, HOME.as_uri()],)))
    check('no other program may send', 'AccessDenied' in send(mine, uri, other))
    check('a guest’s phone gets none', 'Only your own phones' in send(guest, uri))
    check('an older phone app is to be updated', 'Update Niro Control on Old' in send(old, uri))
    check('a folder isn’t sent', 'not folders' in send(mine, HOME.as_uri()))
    check('the file is on its way', send(mine, uri) == '')
    put = until('the phone is told of it', lambda: mine.told('file-put', name=report.name))
    until('it comes whole', lambda: mine.told('file-end', stream=put['stream'], ok=True))
    check('the bytes are the same', bytes(mine.pieces[put['stream']]) == report.read_bytes())
    check('the island sees it under way', (phones()['Mine']['sending'] or {}).get('name') == report.name)
    mine.say({'t': 'file-put-done', 'stream': put['stream'], 'name': report.name})
    until('the island hears it arrived', lambda: ('Sent', 'Mine', report.name, '') in signals)
    check('and is done', phones()['Mine']['sending'] is None)
    check('other phones got nothing', not guest.told('file-put') and not old.told('file-put'))

    # A full Shelf: three from the phone, the report, the folder, and one more.
    mine.offer('six', 'six.txt', 1)
    mine.give('six', b'6')
    until(None, lambda: len(shelf()) == 6)
    mine.offer('seven', 'seven.txt', 1)
    until('a full Shelf refuses', lambda: mine.told('file-refused', id='seven', why='shelf-full'))

    # The link drops in the middle, both ways.
    call('Shelf1', 'Remove', GLib.Variant('(s)', ((SHELF / 'six.txt').as_uri(),)))
    mine.offer('half', 'half.bin', 1000)
    ask = until(None, lambda: mine.told('file-get', id='half'))
    mine.frame(1, struct.pack('>I', ask['stream']) + b'x' * 500)
    until('half a file is a hidden part', lambda: len(parts()) == 1 and len(shelf()) == 5)
    send(mine, uri)
    until(None, lambda: len([m for m in mine.heard if m['t'] == 'file-put']) == 2)
    mine.link.shutdown(socket.SHUT_RDWR)
    until('a dropped link leaves no half file', lambda: not parts() and 'half.bin' not in shelf())
    until('and says the other didn’t arrive', lambda: ('Sent', 'Mine', report.name, 'The phone went out of reach') in signals)

    # An app from before files still does the rest.
    old.say({'t': 'clip', 'text': 'from the old app'})
    until('an older phone app’s clipboard still comes', lambda: ('Clip', 'from the old app') in signals)
finally:
    daemon.terminate()
    daemon.wait(10)
if bad:
    print((HOME / 'daemon.log').read_text()[-3000:])
print(f'{bad} problem(s)')
sys.exit(1 if bad else 0)
