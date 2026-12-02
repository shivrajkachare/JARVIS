package com.jarvis.identity;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Startup contract for the only runtime mode currently implemented by Identity. */
record IdentityRuntimeSettings(Mode mode, InetAddress address) {
    enum Mode { LOCAL_FOUNDATION }

    static IdentityRuntimeSettings from(String profile, String address) {
        if (!"local-foundation".equals(profile)) {
            throw new IllegalStateException("Only the local-foundation JARVIS environment is supported");
        }
        if (!"127.0.0.1".equals(address)) {
            throw new IllegalStateException("The foundation requires server.address=127.0.0.1");
        }
        try {
            return new IdentityRuntimeSettings(Mode.LOCAL_FOUNDATION,
                    InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
        } catch (UnknownHostException e) {
            throw new IllegalStateException("Invalid loopback address", e);
        }
    }
}
