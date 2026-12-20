package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.*;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping(value="/api/v1", produces="application/json")
public class ApiController {
    private final WorkspaceService service;
    public ApiController(WorkspaceService service) { this.service = service; }
    private static String token(HttpServletRequest request) {
        var header = request.getHeader("Authorization");
        return header != null && header.startsWith("Bearer ") ? header.substring(7) : "";
    }
    private static String requestId(HttpServletRequest request) { return (String)request.getAttribute("rid"); }

    @PostMapping(value="/demo/session", consumes="application/json")
    Map<String,Object> demo(HttpServletRequest req, @RequestBody JsonNode body) {
        req.setAttribute("event","demo.login");
        return service.session(token(req),Inputs.text(body,"assignmentId",96),true,requestId(req));
    }
    @PostMapping(value="/session/switch", consumes="application/json")
    Map<String,Object> change(HttpServletRequest req, @RequestBody JsonNode body) {
        req.setAttribute("event","seat.switch");
        return service.session(token(req),Inputs.text(body,"assignmentId",96),false,requestId(req));
    }
    @GetMapping("/workspace")
    Map<String,Object> view(HttpServletRequest req) {
        req.setAttribute("event","workspace.read");
        return service.view(token(req));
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
    @ExceptionHandler({ApiError.class, HttpMessageNotReadableException.class, DataAccessException.class})
    ResponseEntity<?> error(HttpServletRequest req, RuntimeException e) {
        int status = 400;
        String code = "INVALID_INPUT";
        if (e instanceof ApiError a) { status = a.status(); code = a.code(); }
        if (e instanceof DataAccessException) {
            status = e instanceof DuplicateKeyException ? 409 : 503;
            code = status == 409 ? "CONFLICT" : "UNAVAILABLE";
        }
        String rid = requestId(req);
        String type = (String)req.getAttribute("event");
        // A refusal must survive the rollback of the failed command.
        if (!(e instanceof DataAccessException))
            service.denied(token(req), rid, type == null ? "request" : type, code);
        return ResponseEntity.status(status).body(Map.of("requestId",rid,"code",code));
    }
}
