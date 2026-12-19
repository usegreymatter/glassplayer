"""Keeps an emulator walker from outliving its builder: max runtime, one walker per serial, parent watchdog,
and device cleanup on every exit path.

A driver runs its device work through run_guarded(). Once a second a SIGALRM tick checks the deadline and the parent
(os.getppid(), plus GP_PARENT_PID when the builder sets it) and raises WalkerStop into whatever the walker is doing,
a blocked adb call or a sleep included. SIGKILL cannot be caught: the kernel drops the lock, but nothing is restored.
"""
import argparse
import fcntl
import math
import os
import signal
import subprocess
import sys
import time
from pathlib import Path

DEFAULT_MAX_SECONDS = 1500
EXIT_EXPIRED = 124
EXIT_NOT_RUN = 2  # refused, or the parent is gone
TICK = 1.0
CLEANUP_BUDGET = 7.0  # all cleanup commands together
CLEANUP_TIMEOUT = 3.0  # each of them
HARD_GRACE = 9.0  # after a stop the process is gone within this, whatever is still hanging


class WalkerStop(BaseException):
    """A BaseException, so a driver's `except Exception` cannot swallow it."""


def positive_seconds(text):
    value = float(text)
    if not (value > 0 and math.isfinite(value)):
        raise argparse.ArgumentTypeError("must be a finite number greater than 0")
    return value


def add_max_seconds(parser):
    parser.add_argument("--max-seconds", type=positive_seconds, default=DEFAULT_MAX_SECONDS,
                        help=f"stop with a partial verdict and exit {EXIT_EXPIRED} (default {DEFAULT_MAX_SECONDS})")


def warn(text):
    try:
        print(text, file=sys.stderr, flush=True)
    except (OSError, ValueError):
        pass  # the parent took the pipe with it


def pid_alive(pid):
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    return True


def env_parent():
    raw = os.environ.get("GP_PARENT_PID", "").strip()
    if not raw:
        return None
    if not raw.isdigit() or int(raw) <= 1:
        raise RuntimeError(f"GP_PARENT_PID must be a process id above 1, got {raw!r}")
    return int(raw)


# ---- one walker per serial ----

def lock_path(serial, lock_dir=None):
    return Path(lock_dir or Path.home() / ".cache") / f"gp-reach-{serial}.lock"


def acquire_lock(serial, lock_dir=None):
    """The open lock file, holding our pid; None while another walker lives.

    The flock decides, not the pid in the file: the kernel drops it when the holder dies, so a stale file is taken
    over without a race and a reused pid cannot block anyone. The file is never deleted, for the same reason.
    """
    path = lock_path(serial, lock_dir)
    path.parent.mkdir(parents=True, exist_ok=True)
    handle = open(path, "a+", encoding="utf-8")
    try:
        fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        handle.close()
        return None
    handle.truncate(0)
    handle.write(f"{os.getpid()}\n")
    handle.flush()
    return handle


def release_lock(handle):
    handle.truncate(0)
    handle.close()


def lock_holder(path):
    """The pid written in the lock file, or "?" when it is empty or cannot be read (removed since the refusal)."""
    try:
        return path.read_text().strip() or "?"
    except (OSError, ValueError):
        return "?"


# ---- device cleanup ----

def run_adb(argv, timeout):
    # its own session: a Ctrl-C or a group kill aimed at the walker must not take the cleanup down too
    done = subprocess.run(argv, capture_output=True, text=True, timeout=timeout, start_new_session=True)
    if done.returncode != 0:
        raise RuntimeError(f"exit {done.returncode}: {done.stderr.strip()}")


def restore_device(serial, package, extra=(), runner=run_adb):
    """en-US app locale, no adb forwards, then the driver's own resets. A failure does not skip the rest."""
    commands = (("shell", "cmd", "locale", "set-app-locales", package, "--locales", "en-US"),
                ("forward", "--remove-all"), *extra)
    deadline = time.monotonic() + CLEANUP_BUDGET
    for args in commands:
        try:
            left = deadline - time.monotonic()
            if left <= 0:
                raise RuntimeError("cleanup time budget spent")
            runner(["adb", "-s", serial, *args], min(CLEANUP_TIMEOUT, left))
        except Exception as error:
            warn(f"RESET FAILED {' '.join(args)}: {error}")


# ---- stop conditions ----

class _Watch:
    def __init__(self, max_seconds):
        self.max_seconds = max_seconds
        self.deadline = time.monotonic() + max_seconds
        self.start_ppid = os.getppid()
        self.env_ppid = env_parent()
        self.reason = None
        self.code = 0
        self.stopped_at = 0.0
        self.cleaning = False  # set for good once cleanup starts; nothing may interrupt it

    def parent_gone(self):
        ppid = os.getppid()
        if ppid == 1 or ppid != self.start_ppid:
            return True
        return self.env_ppid is not None and not pid_alive(self.env_ppid)

    def stop(self, reason, code):
        if self.reason is None:
            self.reason, self.code, self.stopped_at = reason, code, time.monotonic()
        if not self.cleaning:
            raise WalkerStop(self.reason)

    def on_signal(self, signum, _frame):
        self.stop(f"signal {signal.Signals(signum).name}", 128 + signum)

    def on_tick(self, _signum, _frame):
        if self.reason is not None:
            if time.monotonic() - self.stopped_at > HARD_GRACE:
                os._exit(self.code)
            self.stop(self.reason, self.code)  # again, in case the first raise was lost
        elif self.cleaning:
            return
        elif time.monotonic() >= self.deadline:
            self.stop(f"--max-seconds {self.max_seconds:g} expired", EXIT_EXPIRED)
        elif self.parent_gone():
            self.stop("parent process is gone", EXIT_NOT_RUN)


def run_guarded(body, *, serial, package, max_seconds=DEFAULT_MAX_SECONDS, wait=False, extra_cleanup=(),
                on_stop=None, runner=run_adb, lock_dir=None):
    """Runs body() as the only walker on `serial` and returns the exit code.

    on_stop(reason) is called when body() did not finish, after the device is restored: write the partial verdict
    there. A walker that never got the lock never touched the device, so it restores nothing.
    """
    watch = _Watch(max_seconds)
    signums = [signal.SIGTERM, signal.SIGINT, signal.SIGALRM]
    if signal.getsignal(signal.SIGHUP) != signal.SIG_IGN:  # nohup keeps it ignored
        signums.append(signal.SIGHUP)
    previous = {}
    lock = None
    finished = False
    code = EXIT_NOT_RUN
    try:
        try:
            for signum in signums:
                handler = watch.on_tick if signum == signal.SIGALRM else watch.on_signal
                previous[signum] = signal.signal(signum, handler)
            if watch.parent_gone():
                watch.stop("parent process is gone", EXIT_NOT_RUN)
            signal.setitimer(signal.ITIMER_REAL, min(TICK, max_seconds), TICK)
            lock = acquire_lock(serial, lock_dir)
            while lock is None and wait:
                time.sleep(TICK)
                lock = acquire_lock(serial, lock_dir)
            if lock is None:
                path = lock_path(serial, lock_dir)
                warn(f"ERROR another walker is running (pid {lock_holder(path)}, lock {path})")
            else:
                code = body()
                finished = True
        finally:
            watch.cleaning = True
            if lock is not None:
                restore_device(serial, package, extra_cleanup, runner)
                if not finished and on_stop:
                    gone = "parent process is gone" if watch.parent_gone() else "the walk raised an error"
                    try:
                        on_stop(watch.reason or gone)
                    except Exception as error:
                        warn(f"partial verdict not fully written: {error}")
                release_lock(lock)
    except WalkerStop:
        pass
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)
        for signum, handler in previous.items():
            signal.signal(signum, handler)
    if watch.reason is None:
        return code
    warn(f"STOPPED: {watch.reason}")
    return watch.code
