"""Walker guard tests. No emulator: adb is a fake runner in-process, and a fake `adb` on PATH for the real drivers.

Run: python3 -m unittest tools/test_gp_walker_guard.py
"""
import os
import signal
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
import gp_walker_guard as guard  # noqa: E402

SERIAL = "emulator-5554"
PKG = "com.glassplayer.tv"
LOCALE_RESTORE = f"shell cmd locale set-app-locales {PKG} --locales en-US"
FORWARD_RESET = "forward --remove-all"
FAKE_ADB = """#!{python}
import os, sys, time
args = " ".join(sys.argv[3:])  # after -s SERIAL
with open(os.environ["FAKE_ADB_LOG"], "a") as log:
    log.write(args + "\\n")
if os.environ["FAKE_ADB_HANG"] in args:
    time.sleep(60)
if "getprop" in args:
    print("1")
elif "dumpsys" in args:
    print("versionName=9.9.9")
"""
# driver -> (arguments, the adb call it hangs in, where its partial verdict goes under HOME/.hermes/operations)
DRIVERS = {
    "gp-d6-reach.py": (["--profiles", "720p", "--screens", "home"], "logcat -c",
                       "workspaces/gp-d6-logs/reach-gate.md"),
    "gp-d10-shots.py": ([], "wm size 1920x1080", "receipts/glassplayer/d10-evidence/partial-verdict.txt"),
    "gp-layout-shift.py": ([], "force-stop", "workspaces/gp-d9-logs/layout-shift.md"),
}


def wait_until(condition, seconds=10.0):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if condition():
            return True
        time.sleep(0.05)
    return bool(condition())


def kill_if_alive(pid):
    try:
        os.kill(pid, signal.SIGKILL)
    except ProcessLookupError:
        pass


class Base(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        env = mock.patch.dict(os.environ)
        env.start()
        self.addCleanup(env.stop)
        os.environ.pop("GP_PARENT_PID", None)

    def spawn(self, argv, **kwargs):
        process = subprocess.Popen(argv, **kwargs)

        def finish():
            process.kill()
            process.communicate()

        self.addCleanup(finish)
        return process

    def assert_lock_free(self, lock_dir):
        handle = guard.acquire_lock(SERIAL, lock_dir)
        self.assertIsNotNone(handle, "the lock is still held")
        guard.release_lock(handle)


class LockTest(Base):
    def test_second_walker_is_refused_until_release(self):
        first = guard.acquire_lock(SERIAL, self.tmp)
        self.assertEqual(guard.lock_path(SERIAL, self.tmp).read_text().strip(), str(os.getpid()))
        self.assertIsNone(guard.acquire_lock(SERIAL, self.tmp))
        other = guard.acquire_lock("emulator-5556", self.tmp)
        self.assertIsNotNone(other, "the lock is per serial")
        guard.release_lock(other)
        guard.release_lock(first)
        self.assert_lock_free(self.tmp)

    def test_stale_lock_of_a_dead_pid_is_taken_over(self):
        dead = subprocess.Popen([sys.executable, "-c", "pass"])
        dead.wait()
        guard.lock_path(SERIAL, self.tmp).write_text(f"{dead.pid}\n")
        handle = guard.acquire_lock(SERIAL, self.tmp)
        self.assertIsNotNone(handle)
        self.assertEqual(guard.lock_path(SERIAL, self.tmp).read_text().strip(), str(os.getpid()))
        guard.release_lock(handle)

    def test_lock_of_a_killed_holder_is_taken_over(self):
        code = ("import sys, time; sys.path.insert(0, sys.argv[1]); import gp_walker_guard as g\n"
                "held = g.acquire_lock(sys.argv[2], sys.argv[3]); print('held', flush=True); time.sleep(60)")
        holder = self.spawn([sys.executable, "-c", code, str(TOOLS), SERIAL, str(self.tmp)], stdout=subprocess.PIPE)
        self.assertEqual(holder.stdout.readline().strip(), b"held")
        self.assertIsNone(guard.acquire_lock(SERIAL, self.tmp))
        holder.kill()
        holder.wait()
        self.assert_lock_free(self.tmp)


class ArgumentTest(Base):
    def test_max_seconds_must_be_finite_and_positive(self):
        for text in ("0", "-1", "nan", "inf", "-inf"):
            with self.subTest(text=text), self.assertRaises(guard.argparse.ArgumentTypeError):
                guard.positive_seconds(text)
        self.assertEqual(guard.positive_seconds("1.5"), 1.5)

    def test_a_lock_file_removed_before_it_is_read_reports_an_unknown_holder(self):
        self.assertEqual(guard.lock_holder(self.tmp / "gone.lock"), "?")


class RunGuardedTest(Base):
    def setUp(self):
        super().setUp()
        self.calls, self.stops = [], []

    def run_guarded(self, body, runner=None, **kwargs):
        def record(argv, timeout):
            self.calls.append(" ".join(argv[3:]))

        return guard.run_guarded(body, serial=SERIAL, package=PKG, runner=runner or record, lock_dir=self.tmp,
                                 on_stop=self.stops.append, **kwargs)

    def assert_restored(self):
        self.assertEqual(self.calls, [LOCALE_RESTORE, FORWARD_RESET])
        self.assert_lock_free(self.tmp)

    def test_normal_return_restores_and_keeps_the_code(self):
        before = signal.getsignal(signal.SIGTERM)
        self.assertEqual(self.run_guarded(lambda: 1), 1)
        self.assertEqual(self.stops, [])
        self.assertEqual(signal.getsignal(signal.SIGTERM), before)
        self.assertEqual(signal.getitimer(signal.ITIMER_REAL), (0.0, 0.0))
        self.assert_restored()

    def test_an_error_still_restores(self):
        def body():
            raise RuntimeError("boom")

        with self.assertRaises(RuntimeError):
            self.run_guarded(body)
        self.assertEqual(self.stops, ["the walk raised an error"])
        self.assert_restored()

    def test_expiry_exits_124_even_through_except_exception(self):
        def body():
            while True:
                try:
                    time.sleep(30)
                except Exception:
                    pass

        started = time.monotonic()
        self.assertEqual(self.run_guarded(body, max_seconds=0.3), 124)
        self.assertLess(time.monotonic() - started, 5)
        self.assertIn("expired", self.stops[0])
        self.assert_restored()

    def test_signals_restore(self):
        for signum in (signal.SIGTERM, signal.SIGINT):
            with self.subTest(signum=signum):
                self.calls.clear()

                def body():
                    os.kill(os.getpid(), signum)
                    time.sleep(30)

                self.assertEqual(self.run_guarded(body), 128 + signum)
                self.assert_restored()

    def test_a_signal_during_cleanup_does_not_cut_it_short(self):
        def runner(argv, timeout):
            os.kill(os.getpid(), signal.SIGTERM)
            self.calls.append(" ".join(argv[3:]))

        self.assertEqual(self.run_guarded(lambda: 0, runner=runner), 128 + signal.SIGTERM)
        self.assert_restored()

    def test_a_failed_cleanup_command_does_not_skip_the_rest(self):
        def runner(argv, timeout):
            self.calls.append(" ".join(argv[3:]))
            raise subprocess.TimeoutExpired(argv, timeout)

        self.assertEqual(self.run_guarded(lambda: 0, runner=runner, extra_cleanup=(("shell", "x"),)), 0)
        self.assertEqual(self.calls, [LOCALE_RESTORE, FORWARD_RESET, "shell x"])

    def test_refused_walker_runs_nothing_and_leaves_the_device_alone(self):
        held = guard.acquire_lock(SERIAL, self.tmp)
        self.addCleanup(guard.release_lock, held)
        ran = []
        self.assertNotEqual(self.run_guarded(lambda: ran.append(1)), 0)
        self.assertEqual((ran, self.calls, self.stops), ([], [], []))

    def test_waiting_for_the_lock_counts_into_max_seconds(self):
        held = guard.acquire_lock(SERIAL, self.tmp)
        self.addCleanup(guard.release_lock, held)
        self.assertEqual(self.run_guarded(lambda: 0, wait=True, max_seconds=0.3), 124)
        self.assertEqual(self.calls, [])


class DriverTest(Base):
    """The real driver scripts against a fake adb, with HOME in the temporary folder."""

    def setUp(self):
        super().setUp()
        bin_dir = self.tmp / "bin"
        bin_dir.mkdir()
        adb = bin_dir / "adb"
        adb.write_text(FAKE_ADB.format(python=sys.executable))
        adb.chmod(0o755)
        self.log = self.tmp / "adb.log"
        os.environ.update(HOME=str(self.tmp), FAKE_ADB_LOG=str(self.log),
                          PATH=f"{bin_dir}{os.pathsep}{os.environ['PATH']}")

    def command(self, script, *extra):
        args, hang, _ = DRIVERS[script]
        os.environ["FAKE_ADB_HANG"] = hang
        return [sys.executable, str(TOOLS / script), *args, *extra]

    def calls(self):
        return self.log.read_text().splitlines() if self.log.exists() else []

    def hanging(self, script):
        return any(DRIVERS[script][1] in call for call in self.calls())

    def start(self, script):
        walker = self.spawn(self.command(script), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertTrue(wait_until(lambda: self.hanging(script)), self.calls())
        return walker

    def assert_stopped_cleanly(self, script):
        self.assertIn(LOCALE_RESTORE, self.calls())
        self.assertIn(FORWARD_RESET, self.calls())
        verdict = self.tmp / ".hermes/operations" / DRIVERS[script][2]
        self.assertTrue(wait_until(lambda: verdict.exists() and "PARTIAL VERDICT" in verdict.read_text()))
        self.assert_lock_free(self.tmp / ".cache")

    def test_max_seconds_stops_every_driver_with_124(self):
        for script in DRIVERS:
            with self.subTest(script=script):
                self.log.unlink(missing_ok=True)
                done = subprocess.run(self.command(script, "--max-seconds", "3"), capture_output=True, timeout=30)
                self.assertEqual(done.returncode, 124, done.stderr)
                self.assert_stopped_cleanly(script)

    def test_second_driver_is_refused(self):
        held = guard.acquire_lock(SERIAL, self.tmp / ".cache")
        self.addCleanup(guard.release_lock, held)
        for script in DRIVERS:
            with self.subTest(script=script):
                done = subprocess.run(self.command(script), capture_output=True, timeout=30)
                self.assertEqual(done.returncode, 2, done.stderr)
                self.assertEqual(self.calls(), [])

    def test_layout_shift_startup_error_exits_2(self):
        os.environ["GP_PARENT_PID"] = "not-a-pid"
        done = subprocess.run(self.command("gp-layout-shift.py"), capture_output=True, timeout=30)
        self.assertEqual(done.returncode, 2, done.stderr)
        self.assertIn(b"ERROR GP_PARENT_PID", done.stderr)
        self.assertEqual(self.calls(), [])

    def test_sigterm_restores(self):
        walker = self.start("gp-d6-reach.py")
        walker.terminate()
        walker.communicate(timeout=10)
        self.assertEqual(walker.returncode, 128 + signal.SIGTERM)
        self.assert_stopped_cleanly("gp-d6-reach.py")

    def test_walker_exits_when_its_parent_dies(self):
        code = ("import subprocess, sys, time\n"
                "walker = subprocess.Popen(sys.argv[1:], stdout=subprocess.PIPE, stderr=subprocess.PIPE)\n"
                "print(walker.pid, flush=True); time.sleep(60)")
        command = self.command("gp-d6-reach.py")
        builder = self.spawn([sys.executable, "-c", code, *command], stdout=subprocess.PIPE)
        walker = int(builder.stdout.readline())
        self.addCleanup(kill_if_alive, walker)
        self.assertTrue(wait_until(lambda: self.hanging("gp-d6-reach.py")), self.calls())
        builder.kill()
        builder.wait()
        self.assertTrue(wait_until(lambda: not guard.pid_alive(walker), 10), "the walker outlived its parent")
        self.assert_stopped_cleanly("gp-d6-reach.py")

    def test_walker_exits_when_gp_parent_pid_dies(self):
        builder = self.spawn([sys.executable, "-c", "import time; time.sleep(60)"])
        os.environ["GP_PARENT_PID"] = str(builder.pid)
        walker = self.start("gp-d6-reach.py")
        builder.kill()
        builder.wait()
        walker.communicate(timeout=10)
        self.assertEqual(walker.returncode, 2)
        self.assert_stopped_cleanly("gp-d6-reach.py")


if __name__ == "__main__":
    unittest.main()
