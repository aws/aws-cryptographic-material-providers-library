// Copyright Amazon.com Inc. or its affiliates. All Rights Reserved.
// SPDX-License-Identifier: Apache-2.0

// Controls that the commons test runner sends between tests.

package main

import (
	"io"
	"net/http"
	"runtime/coverage"
	"sync"
)

var coverageLock sync.Mutex

// setMutant answers POST /control/mutant: it turns on the mutant whose id is
// the body. Only the mutation tool's build, with the testserver_mutants tag, sets it.
var setMutant http.HandlerFunc

// dumpCoverage answers POST /control/coverage: it writes the coverage counters
// to the directory named in the body, then sets them all to zero. The runner
// calls it after each test, so each directory holds the lines one test ran.
// It works only in a binary built with -cover -covermode=atomic.
func dumpCoverage(w http.ResponseWriter, r *http.Request) {
	coverageLock.Lock()
	defer coverageLock.Unlock()
	directory, err := io.ReadAll(r.Body)
	if err == nil {
		err = coverage.WriteMetaDir(string(directory))
	}
	if err == nil {
		err = coverage.WriteCountersDir(string(directory))
	}
	if err == nil {
		err = coverage.ClearCounters()
	}
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusOK)
}
