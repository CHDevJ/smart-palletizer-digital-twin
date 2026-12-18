package com.example.demo.control;

import com.example.demo.control.ControlService.ControlRequest;
import com.example.demo.control.ControlService.ControlState;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/control")
@RequiredArgsConstructor
public class ControlController {

    private final ControlService controlService;

    @GetMapping
    public ControlState state() {
        return controlService.state();
    }

    @PostMapping
    public ControlState apply(@RequestBody ControlRequest request) {
        return controlService.apply(request);
    }
}
