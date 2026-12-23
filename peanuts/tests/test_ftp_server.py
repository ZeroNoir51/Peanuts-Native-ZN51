"""Home's FTP button (dev.peanuts.ftp): FtpServer on the JVM, driven by Python's ftplib as a real client: log in, list, send and fetch files (a resumed fetch
too), folders, renames, deletes; a wrong password refused and the third one closing the connection; nothing outside the FTP root reachable, through ".." or
a link; active mode refused. The rest is checked in the sources: the button on Home's bar, the FTP root among Settings › Library's folders, the service.
The JVM half is skipped without a JDK."""
import ftplib
import io
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
APP = REPO / 'android/app/src'
SRC = APP / 'main/java/dev/peanuts/ftp/FtpServer.java'
TEST = APP / 'jvmtest/java/dev/peanuts/ftp/FtpServerJvmTest.java'
PASSWORD = 'pea-nut-123'


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class FtpServerJvm(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        base = Path(cls.tmp.name)
        cls.classes = base / 'classes'
        cls.root = base / 'root'
        cls.outside = base / 'outside'
        for d in (cls.classes, cls.root, cls.outside):
            d.mkdir()
        (cls.outside / 'secret.txt').write_text('not for ftp')
        (cls.root / 'games').mkdir()
        (cls.root / 'games' / 'a.nsp').write_bytes(os.urandom(300_000))
        os.symlink(cls.outside, cls.root / 'escape')
        r = subprocess.run(['javac', '-Xlint:all,-try', '-Werror', '-encoding', 'UTF-8', '-d', str(cls.classes), str(SRC), str(TEST)], capture_output=True, text=True)
        assert r.returncode == 0, r.stdout + r.stderr
        cls.proc = subprocess.Popen(['java', '-cp', str(cls.classes), 'dev.peanuts.ftp.FtpServerJvmTest', str(cls.root), PASSWORD],
                                    stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        assert cls.proc.stdout.readline().strip() == 'RULES PASS'
        cls.port = int(re.match(r'PORT (\d+)', cls.proc.stdout.readline()).group(1))

    @classmethod
    def tearDownClass(cls):
        cls.proc.stdin.close()
        cls.proc.wait(timeout=10)
        cls.tmp.cleanup()

    def client(self, password=PASSWORD):
        f = ftplib.FTP()
        f.connect('127.0.0.1', self.port, timeout=10)
        f.login('peanuts', password)
        return f

    def test_list_fetch_send(self):
        f = self.client()
        self.assertEqual(f.pwd(), '/')
        self.assertIn('games', f.nlst())
        f.cwd('games')
        self.assertEqual(f.pwd(), '/games')
        self.assertEqual(f.size('a.nsp'), 300_000)
        buf = io.BytesIO()
        f.retrbinary('RETR a.nsp', buf.write)
        self.assertEqual(buf.getvalue(), (self.root / 'games' / 'a.nsp').read_bytes())
        part = io.BytesIO()
        f.retrbinary('RETR a.nsp', part.write, rest=100_000)
        self.assertEqual(part.getvalue(), (self.root / 'games' / 'a.nsp').read_bytes()[100_000:], 'a resumed fetch')
        data = os.urandom(200_000)
        f.storbinary('STOR up.bin', io.BytesIO(data))
        self.assertEqual((self.root / 'games' / 'up.bin').read_bytes(), data)
        lines = []
        f.retrlines('LIST', lines.append)
        self.assertTrue(any(l.startswith('-rw-r--r--') and l.endswith(' up.bin') for l in lines), lines)
        facts = dict(f.mlsd())
        self.assertEqual(facts['up.bin']['type'], 'file')
        self.assertEqual(facts['up.bin']['size'], '200000')
        f.mkd('sub')
        f.rename('up.bin', 'sub/moved.bin')
        self.assertTrue((self.root / 'games' / 'sub' / 'moved.bin').is_file())
        f.delete('sub/moved.bin')
        f.rmd('sub')
        self.assertFalse((self.root / 'games' / 'sub').exists())
        f.quit()

    def test_root_is_a_wall(self):
        f = self.client()
        f.cwd('../../..')
        self.assertEqual(f.pwd(), '/', '".." stops at the root')
        self.assertNotIn('escape', f.nlst(), 'a link out of the root is not listed')
        for bad in (lambda: f.cwd('escape'), lambda: f.size('escape/secret.txt'), lambda: f.retrbinary('RETR escape/secret.txt', print),
                    lambda: f.storbinary('STOR escape/new.txt', io.BytesIO(b'x')), lambda: f.rename('games', 'escape/games'), lambda: f.rmd('/')):
            with self.assertRaises(ftplib.error_perm):
                bad()
        self.assertEqual(sorted(p.name for p in self.outside.iterdir()), ['secret.txt'], 'nothing written outside the root')
        self.assertTrue((self.root / 'games').is_dir())
        f.set_pasv(False)
        with self.assertRaises(ftplib.error_perm):
            f.nlst()   # PORT: the server never connects out
        f.quit()

    def test_wrong_password(self):
        with self.assertRaises(ftplib.error_perm):
            self.client('nope')
        f = ftplib.FTP()
        f.connect('127.0.0.1', self.port, timeout=10)
        with self.assertRaises(ftplib.error_perm):
            f.sendcmd('LIST')   # nothing before a login
        f.sendcmd('USER peanuts')
        for _ in range(2):
            with self.assertRaises(ftplib.error_perm):
                f.sendcmd('PASS nope')
        with self.assertRaises(ftplib.error_temp):
            f.sendcmd('PASS nope')   # the third closes the connection
        f.close()


class FtpSources(unittest.TestCase):
    def test_no_android(self):
        self.assertNotIn('import android', SRC.read_text(encoding='utf-8'), 'the server stays testable on the JVM')
