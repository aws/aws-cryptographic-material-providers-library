# Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
# SPDX-License-Identifier: Apache-2.0
"""Controls that the commons test runner sends between tests.

``POST /control/mutant`` switches mutants, for mutation testing.
``POST /control/coverage`` with a file path as the body writes the lines run
since the last call to that coverage.py data file. The runner calls it after
each test, so each file holds one test's lines. It works only when the server
runs under ``coverage run``.

Each test's lines are kept apart with coverage.py's dynamic contexts: every
call starts a new context, and the file gets the lines of the one before. A
context covers every thread, so this also counts the threads that serve the
test runner's kept-alive connections.
"""

import threading

_LOCK = threading.Lock()
# The context that the lines being recorded now belong to. "" is coverage.py's own, before the first call.
_context = [""]
_count = [0]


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
        previous = _context[0]
        _count[0] += 1
        _context[0] = "testserver-%d" % _count[0]
        # Switching saves what was recorded so far under the previous context.
        current.switch_context(_context[0])
        data = current.get_data()
        data.set_query_context(previous)
        out = coverage.CoverageData(basename=path)
        if data.has_arcs():
            out.add_arcs({f: data.arcs(f) for f in data.measured_files() if data.arcs(f)})
        else:
            out.add_lines({f: data.lines(f) for f in data.measured_files() if data.lines(f)})
        data.set_query_contexts(None)
        out.write()
    return 200, ""
