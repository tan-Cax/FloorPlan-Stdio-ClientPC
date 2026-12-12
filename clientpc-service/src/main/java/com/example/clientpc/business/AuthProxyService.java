package com.example.clientpc.business;

import com.example.clientpc.api.auth.AuthProxyUseCase;
import com.example.clientpc.api.auth.ProxyResult;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Service
public class AuthProxyService implements AuthProxyUseCase {

    private final RestClient service;

    public AuthProxyService(RestClient serviceRestClient) {
        this.service = serviceRestClient;
    }

    @Override
    public ProxyResult register(String body, String cookie) {
        return forwardPost("/api/auth/register", body, cookie);
    }

    @Override
    public ProxyResult login(String body, String cookie) {
        return forwardPost("/api/auth/login", body, cookie);
    }

    @Override
    public ProxyResult me(String cookie) {
        return forwardGet("/api/auth/me", cookie);
    }

    @Override
    public ProxyResult logout(String cookie) {
        return forwardPost("/api/auth/logout", null, cookie);
    }

    private ProxyResult forwardPost(String path, String body, String cookie) {
        RestClient.RequestBodySpec spec = service.post().uri(path);
        if (cookie != null && !cookie.isBlank()) {
            spec.header(HttpHeaders.COOKIE, cookie);
        }
        if (body != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        return spec.exchange((req, res) -> toResult(res));
    }

    private ProxyResult forwardGet(String path, String cookie) {
        RestClient.RequestHeadersSpec<?> spec = service.get().uri(path);
        if (cookie != null && !cookie.isBlank()) {
            spec.header(HttpHeaders.COOKIE, cookie);
        }
        return spec.exchange((req, res) -> toResult(res));
    }

    private ProxyResult toResult(ClientHttpResponse response) throws IOException {
        String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
        return new ProxyResult(
                response.getStatusCode().value(),
                response.getHeaders().getOrEmpty(HttpHeaders.SET_COOKIE),
                body
        );
    }
}
