package com.example.clientpc.auth;

public interface AuthProxyUseCase {

    ProxyResult register(String body, String cookie);

    ProxyResult login(String body, String cookie);

    ProxyResult me(String cookie);

    ProxyResult logout(String cookie);
}
