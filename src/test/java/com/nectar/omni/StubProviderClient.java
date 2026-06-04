package com.nectar.omni;

class StubProviderClient extends ProviderClient {

    volatile boolean shouldFail = false;

    @Override
    void send(String provider, String toIdentity, String text) {
        if (shouldFail) {
            throw new IllegalStateException("provedor indisponivel");
        }
    }
}
