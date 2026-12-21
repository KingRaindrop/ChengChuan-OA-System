package com.group.oa;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** The request, exception, action path and business payload are never logged verbatim. */
@Component
public class FailureRecorder {
    private static final Logger log = LoggerFactory.getLogger(FailureRecorder.class);
    private final WorkspaceService service;

    public FailureRecorder(WorkspaceService service) { this.service = service; }

    static String area(String action) {
        return switch (action) {
            case "workspace.read", "calendar.add", "calendar.delete" -> "WORKSPACE";
            case "demo.login", "seat.switch" -> "SESSION";
            case "time.punch", "time.apply", "time.decide", "overtime.apply", "overtime.close",
                 "overtime.decide", "overtime.review", "overtime.settle", "overtime.verify" -> "TIME";
            case "finance.decide", "finance.expense", "finance.purchase" -> "FINANCE";
            case "collab.confirm", "collab.preview", "collab.progress", "collab.read", "collab.send",
                 "collab.ticket", "collab.report", "support.confirm", "support.mine", "support.monitor" -> "COLLAB";
            case "seal.apply", "seal.change", "seal.decide", "seal.evidence", "seal.execute",
                 "seal.return", "seal.review" -> "SEAL";
            case "people.accept", "people.archive", "people.card", "people.claim", "people.clear",
                 "people.decline", "people.freeze", "people.issue", "people.move", "people.repair",
                 "people.restock", "people.returnAsset", "people.score", "people.transfer",
                 "records.accept", "records.approve", "records.confirm", "records.create", "records.draft",
                 "records.inspect", "records.issue", "records.link", "records.payment", "records.receipt",
                 "records.refuse", "records.remind", "records.reopen", "records.report", "records.revise",
                 "records.rework", "records.stop", "gov.authorize", "gov.book", "gov.disable", "gov.enable",
                 "gov.enter", "gov.exam", "gov.exit", "gov.expense", "gov.hosted", "gov.probe", "gov.reject",
                 "gov.returnCar", "gov.sign", "gov.toggle", "gov.withdraw" -> "GOVERNANCE";
            default -> "SYSTEM";
        };
    }

    public void record(HttpServletRequest request, String requestId, int status, String code) {
        if (request.getAttribute("failureRecorded") != null) return;
        request.setAttribute("failureRecorded", true);
        String event = request.getAttribute("event") instanceof String name ? name : "request";
        if ("SYSTEM".equals(area(event))) event = "request";
        try {
            service.denied(ApiController.token(request),requestId,event,status,code);
        } catch (RuntimeException unavailable) {
            // One bounded fallback, including when the database itself cannot start a transaction.
            log.error("audit_unavailable id={} status={} code={}", requestId,status,code);
            return;
        }
        if (status>=500 || "SEAL_AUDIT".equals(code))
            log.error("oa_failure id={} status={} area={} code={}", requestId,status,area(event),code);
    }
}
