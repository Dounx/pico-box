// SPDX-License-Identifier: GPL-2.0-only
// AIDL contract between the PicoBox UI process and the shell-uid user
// service that Shizuku starts for us.  Transaction id 16777114 is reserved
// by the Shizuku server for "destroy".
package com.dounx.picobox;

interface IPicoShell {
    void destroy() = 16777114;

    /** Run `sh -c cmd`, return merged stdout+stderr (truncated to ~400 KB). */
    String exec(String cmd, int timeoutSec) = 1;

    /** Effective uid of the service process (2000 while bound through Shizuku). */
    int uid() = 2;

    /** Service version marker. */
    String version() = 3;

    /**
     * Run `sh -c cmd`, return {merged stdout+stderr, decimal exit code}.
     * Exit code 124 means the command timed out, 127 means it failed to start.
     */
    String[] execResult(String cmd, int timeoutSec) = 4;
}
