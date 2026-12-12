package com.example.clientpc.web;

import com.example.clientpc.api.auth.AuthProxyUseCase;
import com.example.clientpc.api.auth.ProxyResult;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthProxyController {

    private final AuthProxyUseCase authProxy;

    public AuthProxyController(AuthProxyUseCase authProxy) {
        this.authProxy = authProxy;
    }

    @PostMapping("/register")
    public ResponseEntity<String> register(@RequestBody String body, HttpServletRequest request) {
        return toResponse(authProxy.register(body, request.getHeader(HttpHeaders.COOKIE)));
    }

    @PostMapping("/login")
    public ResponseEntity<String> login(@RequestBody String body, HttpServletRequest request) {
        return toResponse(authProxy.login(body, request.getHeader(HttpHeaders.COOKIE)));
    }

    @GetMapping("/me")
    public ResponseEntity<String> me(HttpServletRequest request) {
        return toResponse(authProxy.me(request.getHeader(HttpHeaders.COOKIE)));
    }

    @PostMapping("/logout")
    public ResponseEntity<String> logout(HttpServletRequest request) {
        return toResponse(authProxy.logout(request.getHeader(HttpHeaders.COOKIE)));
    }

    private ResponseEntity<String> toResponse(ProxyResult result) {
        HttpHeaders headers = new HttpHeaders();
        if (!result.setCookies().isEmpty()) {
            headers.put(HttpHeaders.SET_COOKIE, result.setCookies());
        }
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setCacheControl("no-store");

        return ResponseEntity.status(result.status())
                .headers(headers)
                .body(result.body());
    }
}
