"""zn51: cloud saves (dev.peanuts.cloud). On the JVM: which side wins (CloudSync.decide), the SSH key's signatures and authorized_keys line, and a game's save
going up from one device and down to another with SaveStore's verified backups and restores, a conflict, an upload over a cloud save that changed meanwhile
refused, the server's history trimmed and a damaged zip refused; then the same over SFTP against a local OpenSSH sshd (skipped without one): an unknown host
key shown to accept, a key the server does not know refused, a host key that differs from the pin refused; and with a password (CLOUD_TEST_PW_USER and
CLOUD_TEST_PW_PASS name a local user that may log in with one): the host key checked before the password is sent, a wrong password tried once and refused.
The hooks, and that the password is kept only sealed, are checked in the sources."""
import os
import shutil
import socket
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
APP = REPO / 'app/src'
J = APP / 'main/java'
SAVES = ['Streams', 'SaveZip', 'SaveStore', 'PackZip', 'CopyPlan', 'GameFile', 'GameList', 'Frontend', 'Pack', 'DumpLayout', 'BuildCheck', 'RomfsCheck',
         'Nup', 'Nsp', 'Zstd', 'Profile', 'ShaderLibs', 'CloudSaveStore']
STUB = '''package dev.peanuts.app;
public final class BuildConfig {
    public static final String NX_PROFILES = "040074A01BF12000\\tDonkey Kong Bananza\\t22852\\tabcdef012345\\t458752 main=aa";
    public static final String NX_DMSH_VK_CHAIN = "6607c8d19abc";
    public static final String NX_DMSH_VK_ABI = "01b52a48538b";
    public static final String NX_DMSH_VK_ABI_COMPAT = "";
}
'''
SSHD = shutil.which('sshd') or ('/usr/sbin/sshd' if os.path.exists('/usr/sbin/sshd') else None)


def free_port():
    s = socket.socket()
    s.bind(('127.0.0.1', 0))
    p = s.getsockname()[1]
    s.close()
    return p


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class CloudSyncJvm(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        t = Path(cls.tmp.name)
        cls.classes = t / 'classes'
        (t / 'BuildConfig.java').write_text(STUB)
        srcs = [str(p) for p in (REPO / 'third_party/jsch/java').rglob('*.java')]
        srcs += [str(J / f'dev/peanuts/app/{n}.java') for n in SAVES]
        srcs += [str(J / f'dev/peanuts/cloud/{n}.java') for n in ('CloudSync', 'EcIdentity', 'SftpRemote')]
        srcs += [str(APP / 'jvmtest/java/dev/peanuts/cloud/CloudSyncJvmTest.java'), str(t / 'BuildConfig.java')]
        (t / 'srcs.txt').write_text('\n'.join(srcs))
        r = subprocess.run(['javac', '-nowarn', '-encoding', 'UTF-8', '-d', str(cls.classes), '@' + str(t / 'srcs.txt')], capture_output=True, text=True)
        assert r.returncode == 0, r.stdout + r.stderr

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def run_test(self, *extra):
        work = Path(self.tmp.name) / ('run-' + str(time.monotonic_ns()))
        work.mkdir()
        r = subprocess.run(['java', '-cp', str(self.classes), 'dev.peanuts.cloud.CloudSyncJvmTest', str(work), *extra], capture_output=True, text=True, timeout=240)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn('ok ', r.stdout)
        return int(r.stdout.split('ok ')[-1].split()[0])

    def test_in_memory(self):
        self.assertGreater(self.run_test(), 80)

    @unittest.skipUnless(SSHD and shutil.which('ssh-keygen'), 'no OpenSSH server')
    def test_sftp(self):
        d = Path(self.tmp.name) / 'sshd'
        d.mkdir()
        os.chmod(d, 0o755)
        for kind in ('ecdsa', 'ed25519'):
            subprocess.run(['ssh-keygen', '-q', '-t', kind, '-N', '', '-f', str(d / f'host_{kind}')], check=True)
        (d / 'authorized_keys').write_text('')
        port = free_port()
        (d / 'sshd_config').write_text(f'''Port {port}
ListenAddress 127.0.0.1
HostKey {d}/host_ed25519
HostKey {d}/host_ecdsa
AuthorizedKeysFile {d}/authorized_keys
PasswordAuthentication yes
KbdInteractiveAuthentication no
PermitRootLogin prohibit-password
StrictModes no
UsePAM no
PidFile {d}/sshd.pid
Subsystem sftp internal-sftp
''')
        os.makedirs('/run/sshd', exist_ok=True)
        p = subprocess.Popen([SSHD, '-D', '-f', str(d / 'sshd_config'), '-E', str(d / 'log')])
        try:
            for _ in range(50):
                try:
                    socket.create_connection(('127.0.0.1', port), 0.2).close()
                    break
                except OSError:
                    time.sleep(0.1)
            user = os.environ.get('USER') or subprocess.run(['id', '-un'], capture_output=True, text=True).stdout.strip()
            home = Path(os.path.expanduser('~' + user))
            before = set(home.glob('PeanutsNativeZN51-*'))
            pw = [os.environ[k] for k in ('CLOUD_TEST_PW_USER', 'CLOUD_TEST_PW_PASS') if os.environ.get(k)]
            self.assertGreater(self.run_test('sftp', '127.0.0.1', str(port), user, str(d / 'authorized_keys'), *(pw if len(pw) == 2 else [])), 100)
            for x in set(home.glob('PeanutsNativeZN51-*')) - before:
                shutil.rmtree(x)
            if len(pw) == 2:
                for x in Path(os.path.expanduser('~' + pw[0])).glob('PeanutsNativeZN51-*'):
                    shutil.rmtree(x, ignore_errors=True)
                fails = (d / 'log').read_text().count('Failed password')
                self.assertEqual(fails, 1, 'a wrong password is tried once, never again on its own (a server may lock out repeated failures)')
        finally:
            p.terminate()
            p.wait(10)


class CloudHooks(unittest.TestCase):
    def test_hooks(self):
        main = (J / 'dev/peanuts/app/MainActivity.java').read_text()
        self.assertIn('if (switched == null && dev.peanuts.cloud.CloudSaves.beforeStart(this, g.titleId, () -> startWithDriver(g, null))) return;', main)
        self.assertIn('dev.peanuts.cloud.CloudSaves.onHome(this);', main)
        page = (J / 'dev/peanuts/ui/GamePage.java').read_text()
        self.assertEqual(page.count('dev.peanuts.cloud.CloudSaves.line(a, f.titleId)'), 2, 'the status line on a handheld and on a phone')
        self.assertIn('card.addView(dev.peanuts.cloud.CloudSettings.row(a).view);', (J / 'dev/peanuts/ui/LibrarySettings.java').read_text())
        self.assertIn('r("Cloud saves", "link")', (J / 'dev/peanuts/ui/SettingsSections.java').read_text())
        self.assertIn('put(m, "Cloud saves",', (J / 'dev/peanuts/ui/SettingsHelp.java').read_text())
        self.assertIn("java.srcDirs += '../third_party/jsch/java'", (APP.parent / 'build.gradle').read_text())
        lib = (J / 'dev/peanuts/ui/Library.java').read_text()
        self.assertIn('if (marks && dev.peanuts.cloud.CloudPrefs.attention(a, r.id())) cover.addView(dev.peanuts.cloud.CloudSaves.dot(a, CoverMarks.size(coverDp)));', lib, "Home's red dot")
        saves = (J / 'dev/peanuts/cloud/CloudSaves.java').read_text()
        for f in ('static void versions(Activity a, String id)', 'static void summary(Activity a)', 'static void syncAll(Activity a, List<String> ids)', 'static String lastOn(Context c, String id)'):
            self.assertIn(f, saves)
        self.assertEqual(saves.count('playTime(r, app, id);'), 5, 'the play time goes with every sync: a start, the page, Sync all, after a game (saved or not)')
        self.assertEqual(page.count('dev.peanuts.cloud.CloudSaves.played('), 2)
        self.assertIn('CloudSaves.summary(a)', (J / 'dev/peanuts/cloud/CloudSettings.java').read_text())

    def test_live(self):
        app = J / 'dev/peanuts/app'
        guard, menu = (app / 'SaveGuard.java').read_text(), (app / 'InGamePanel.java').read_text()
        self.assertIn('if (b != null) dev.peanuts.cloud.CloudLive.saved(a, id, save, b.dir,', guard, 'the finished copy goes up, never the save itself')
        self.assertIn('if (done != null) dev.peanuts.cloud.CloudLive.saved(', menu)
        live = (J / 'dev/peanuts/cloud/CloudLive.java').read_text()
        self.assertIn('arrived(good);', live)
        self.assertIn('if (ok) { v.color = GREEN;', live, 'the arrow turns green only once the server has the save')
        for w in ('CloudPrefs.synced(', 'CloudPrefs.error(', 'CloudPrefs.conflict(', 'CloudPrefs.cloud(', 'CloudPrefs.pending(', 'CloudPrefs.refused(', 'CloudSaves.open('):
            self.assertNotIn(w, live, "the game's process never writes the app's preferences")

    def test_no_secret_kept(self):
        prefs = (J / 'dev/peanuts/cloud/CloudPrefs.java').read_text()
        self.assertIn('putString("password_sealed", CloudSecret.seal(plain))', prefs)
        self.assertEqual(prefs.count('"password_sealed"'), 4, 'the password is only ever kept sealed')
        secret = (J / 'dev/peanuts/cloud/CloudSecret.java').read_text()
        self.assertIn('"AES/GCM/NoPadding"', secret)
        self.assertIn('KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")', secret)
        key = (J / 'dev/peanuts/cloud/CloudKey.java').read_text()
        self.assertIn('"AndroidKeyStore"', key)
        self.assertIn('KeyProperties.PURPOSE_SIGN', key)
        remote = (J / 'dev/peanuts/cloud/SftpRemote.java').read_text()
        self.assertIn('s.setConfig("StrictHostKeyChecking", "yes");', remote)
        self.assertIn('s.setConfig("PreferredAuthentications", "publickey");', remote)
        self.assertIn('@Override public boolean promptPassword(String message) { return false; }', remote)
        saves = (J / 'dev/peanuts/cloud/CloudSaves.java').read_text()
        self.assertIn('catch (SftpRemote.Refused e) { CloudPrefs.refused(c, true); throw e; }', saves)
        self.assertIn('&& !refused(c)', prefs)

    def test_jsch_vendored_unmodified_list(self):
        j = REPO / 'third_party/jsch'
        for f in ('README.md', 'LICENSE.txt', 'LICENSE.JZlib.txt', 'LICENSE.jBCrypt.txt', 'java/com/jcraft/jsch/JSch.java', 'java/com/jcraft/jsch/Version.java'):
            self.assertTrue((j / f).is_file(), f)
        self.assertFalse((j / 'java/com/jcraft/jsch/bc').exists(), 'the Bouncy Castle classes are left out')
        self.assertIn('2.28.10', (j / 'java/com/jcraft/jsch/Version.java').read_text())


if __name__ == '__main__':
    unittest.main()
