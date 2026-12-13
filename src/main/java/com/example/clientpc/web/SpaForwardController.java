package com.example.clientpc.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SpaForwardController {

    @GetMapping({"/login", "/projects", "/projects/**"})
    public String forwardToIndex() {
        return "forward:/index.html";
    }
}
