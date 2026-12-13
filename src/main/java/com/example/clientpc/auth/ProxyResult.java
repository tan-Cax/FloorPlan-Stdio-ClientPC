package com.example.clientpc.auth;

import java.util.List;

public record ProxyResult(int status, List<String> setCookies, String body) {
}
