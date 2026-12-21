package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.*;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping(value="/api/v1", produces="application/json")
public class ApiController {
    private final WorkspaceService service;
    private final FailureRecorder failures;
    public ApiController(WorkspaceService service, FailureRecorder failures) {
        this.service = service;
        this.failures = failures;
    }
    static String token(HttpServletRequest request) {
        var header = request.getHeader("Authorization");
        return header != null && header.startsWith("Bearer ") ? header.substring(7) : "";
    }
    private static String requestId(HttpServletRequest request) { return (String)request.getAttribute("rid"); }
    private static String seat(JsonNode body) {
        if (!body.isObject() || body.size()!=1) throw new ApiError(400,"INVALID_INPUT");
        return Inputs.text(body,"assignmentId",96);
    }

    @PostMapping(value="/demo/session", consumes="application/json")
    Map<String,Object> demo(HttpServletRequest req, @RequestBody JsonNode body) {
        req.setAttribute("event","demo.login");
        return service.session(token(req),seat(body),true,requestId(req));
    }
    @PostMapping(value="/session/switch", consumes="application/json")
    Map<String,Object> change(HttpServletRequest req, @RequestBody JsonNode body) {
        req.setAttribute("event","seat.switch");
        return service.session(token(req),seat(body),false,requestId(req));
    }
    @GetMapping("/workspace")
    Map<String,Object> view(HttpServletRequest req) {
        req.setAttribute("event","workspace.read");
        return service.view(token(req));
    }
    @GetMapping("/support/monitor")
    Map<String,Object> monitor(HttpServletRequest req) {
        req.setAttribute("event","support.monitor");
        return service.monitor(token(req),requestId(req));
    }
    @GetMapping("/support/mine")
    Map<String,Object> mine(HttpServletRequest req) {
        req.setAttribute("event","support.mine");
        return service.myReports(token(req));
    }
    @PostMapping(value="/seal/evidence", consumes="application/json")
    Map<String,Object> evidence(HttpServletRequest req, @RequestBody JsonNode body) {
        req.setAttribute("event","seal.evidence");
        return service.sealEvidence(token(req),body,requestId(req));
    }
    @PostMapping(value="/actions/{action}",consumes="application/json")
    Map<String,Object> action(HttpServletRequest req,@PathVariable String action,@RequestBody JsonNode body) {
        if (!action.matches("[a-z]+[.][a-zA-Z]+") || action.length()>50) throw new ApiError(400,"UNKNOWN_ACTION");
        req.setAttribute("event",action);
        return service.execute(token(req), requestId(req), req.getHeader("Idempotency-Key"),action,body);
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<?> error(HttpServletRequest req, Exception e) {
        int status = 500;
        if (e instanceof ApiError a) status = a.status();
        else if (e instanceof HttpMessageNotReadableException) status = 400;
        else if (e instanceof DuplicateKeyException) status = 409;
        else if (e instanceof DataAccessException || e instanceof TransactionException) status = 503;
        else if (e instanceof ErrorResponse response && response.getStatusCode().isError())
            status = response.getStatusCode().value();
        String code = e instanceof ApiError a ? a.code() : PilotErrorController.codeFor(status);
        String rid = requestId(req);
        failures.record(req,rid,status,code);
        return ResponseEntity.status(status).body(Map.of("requestId",rid,"code",code));
    }
}
