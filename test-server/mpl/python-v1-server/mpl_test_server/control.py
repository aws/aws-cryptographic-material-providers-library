# Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
# SPDX-License-Identifier: Apache-2.0
"""Controls that the commons test runner sends between tests.

``POST /control/mutant`` switches mutants, for mutation testing.
``POST /control/coverage`` with a file path as the body writes the lines run
since the last call to that coverage.py data file, then starts counting again
from zero. The runner calls it after each test, so each file holds one test's
lines. It works only when the server runs under ``coverage run``.
"""

import threading

_LOCK = threading.Lock()


def set_mutant(body):
    """Answers ``POST /control/mutant``: turns on the mutant whose id is the body. It works only when
    the mutation tool put its testserver_mutant module on PYTHONPATH. Returns (HTTP status, message)."""
    try:
        import testserver_mutant
    except ImportError:
        return 404, "this server has no mutant switch"
    try:
        testserver_mutant.set(int(body.strip()))
    except ValueError as exc:
        return 400, "bad mutant id: %s" % exc
    return 200, ""


def dump_coverage(path):
    """Returns (HTTP status, message)."""
    try:
        import coverage
    except ImportError:
        return 404, "coverage.py is not installed"
    current = coverage.Coverage.current()
    if current is None:
        return 404, "the server is not running under coverage.py"
    with _LOCK:
        current.stop()
        try:
            out = coverage.CoverageData(basename=path)
            out.update(current.get_data())
            out.write()
            current.erase()
        finally:
            current.start()
    return 200, ""
