package com.example.clientpc.api.auth;

public interface AuthProxyUseCase {

    ProxyResult register(String body, String cookie);

    ProxyResult login(String body, String cookie);

    ProxyResult me(String cookie);

    ProxyResult logout(String cookie);
}
