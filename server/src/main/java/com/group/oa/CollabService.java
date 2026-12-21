package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class CollabService {
    private final JdbcTemplate db;
    private final Directory directory;
    private final Clock clock;
    private final CollabDesk desk;

    public CollabService(JdbcTemplate db, Directory directory, Clock clock) {
        this.db = db;
        this.directory = directory;
        this.clock = clock;
        this.desk = new CollabDesk(db, directory, clock);
    }

    public void seed() {
        for (String seat : List.of("ma", "mb", "dir")) {
            Actor owner = directory.require(seat);
            String dept = owner.deptName();
            db.update("INSERT INTO collab_document VALUES (?,?,?,?,?)", "guide-" + seat,
                owner.deptId(), dept + " · 交接指引", "INTERNAL",
                "01   交接前核对任务和负责人。\n02   按事项登记办理进度，原件保留在本部门。\n03   确认接收人已获得办理权限，再移交待办。");
            db.update("INSERT INTO collab_document VALUES (?,?,?,?,?)", "review-" + seat,
                owner.deptId(), dept + " · 管理复盘", "RESTRICTED",
                "本周期重点核查跨岗交接与职责分离。已完成事项交由指定保管人归档。");
        }
        Timestamp now = Timestamp.from(clock.instant());
        db.update("INSERT INTO collab_message VALUES (?,?,?,?,?,?,?,?)",
            "mail-guide", "a1", "MAIL", "请确认本周交接安排", "交接步骤已整理，请查阅部门指引。", "guide-ma", null, now);
        db.update("INSERT INTO collab_delivery VALUES (?,?,?,NULL)", "mail-guide", "ma", "TO");
        db.update("INSERT INTO collab_delivery VALUES (?,?,?,NULL)", "mail-guide", "a2", "CC");
        db.update("INSERT INTO collab_message VALUES (?,?,?,?,?,?,?,?)",
            "im-sync", "a2", "IM", "", "下午的评审材料已整理好，请确认时间。", null, null, now);
        db.update("INSERT INTO collab_delivery VALUES (?,?,?,NULL)", "im-sync", "ma", "TO");
        desk.seed();
    }

    public Object command(Actor actor, String action, JsonNode body) {
        return command(actor,action,body,null);
    }

    Object command(Actor actor, String action, JsonNode body, String scope) {
        Actor me = directory.require(actor.assignmentId());
        return switch (action) {
            case "collab.send" -> send(me, body);
            case "collab.read" -> read(me, body);
            case "collab.preview" -> preview(me, body);
            case "collab.ticket", "collab.progress", "collab.confirm" -> desk.command(me, action, body, scope);
            default -> throw new ApiError(400, "UNKNOWN_ACTION");
        };
    }

    static void fields(JsonNode body, String... keys) {
        Set<String> allowed = Set.of(keys);
        if (body == null || !body.isObject()) throw invalid();
        body.fieldNames().forEachRemaining(k -> { if (!allowed.contains(k)) throw invalid(); });
    }

    static ApiError invalid() { return new ApiError(400, "INVALID_INPUT"); }
    private static ApiError denied() { return new ApiError(403, "COMM_DENIED"); }
    private static ApiError docDenied() { return new ApiError(403, "DOC_DENIED"); }
    private static boolean privileged(Actor seat) {
        return Set.of("MANAGER", "DIRECTOR").contains(seat.role());
    }

    private static boolean allowed(Actor a, Actor b) {
        if (a == null || b == null || a.personId().equals(b.personId())) return false;
        return a.assignmentId().equals(b.managerId()) || b.assignmentId().equals(a.managerId())
            || (a.deptId().equals(b.deptId()) && a.role().equals(b.role()));
    }

    private Map<String, Actor> directoryIndex() {
        return directory.active().stream().collect(Collectors.toMap(Actor::assignmentId, a -> a));
    }

    record Contact(String id, String name, String deptName) {}
    record Document(String id, String title, String classification) {}
    record Preview(String id, String contents, String watermark, String expiresAt) {}
    record Envelope(String id, String sender, String channel, String subject, String contents,
                    String documentId, String sourceId, String createdAt, boolean sent, boolean unread) {}
    record Message(Envelope message, List<String> to, List<String> cc, List<String> bcc,
                   List<String> forwardTargets) {}
    record Delivery(String id, String type) {}

    private Map<String, Document> documents(Actor me) {
        return db.query("""
            SELECT id, title, classification FROM collab_document
            WHERE dept_id=? AND (classification='INTERNAL' OR (classification='RESTRICTED' AND ?=TRUE)) ORDER BY id
            """, (rs,n) -> new Document(rs.getString(1), rs.getString(2), rs.getString(3)),
            me.deptId(), privileged(me) && Compliance.passed(db, me, clock.instant())).stream().collect(Collectors.toMap(
                Document::id, d -> d, (a,b) -> a, LinkedHashMap::new));
    }

    private Object preview(Actor me, JsonNode body) {
        fields(body, "id");
        String doc = Inputs.text(body, "id", 64);
        if (!documents(me).containsKey(doc)) throw docDenied();
        String ref = UUID.randomUUID().toString();
        db.update("INSERT INTO collab_preview VALUES (?,?,?,?)", ref, me.assignmentId(), doc, Timestamp.from(clock.instant()));
        return Map.of("id", ref);
    }

    private Optional<Preview> lastPreview(Actor me) {
        return db.query("""
            SELECT d.id, d.contents, p.id, p.opened_at
            FROM collab_preview p JOIN collab_document d ON d.id=p.document_id
            WHERE p.viewer=? AND d.dept_id=? AND (d.classification='INTERNAL' OR (d.classification='RESTRICTED' AND ?=TRUE))
              AND p.opened_at>? ORDER BY p.opened_at DESC, p.id DESC LIMIT 1
            """, (rs,n) -> {
                Instant at = rs.getTimestamp(4).toInstant();
                String emp = me.empNo();
                String mask = "***" + emp.substring(Math.max(0, emp.length() - 3));
                String mark = me.name() + " · " + mask + " · " + me.assignmentId() + " · "
                    + at.toString().substring(0, 19) + "Z · " + rs.getString(3).substring(0, 8);
                return new Preview(rs.getString(1), rs.getString(2), mark, at.plusSeconds(90).toString());
            }, me.assignmentId(), me.deptId(), privileged(me) && Compliance.passed(db, me, clock.instant()), Timestamp.from(clock.instant().minusSeconds(90)))
            .stream().findFirst();
    }

    private static List<String> addresses(JsonNode body, String name) {
        if (!body.has(name)) return List.of();
        JsonNode value = body.get(name);
        if (!value.isArray() || value.size() > 100) throw invalid();
        List<String> ids = new ArrayList<>();
        for (JsonNode id : value) {
            if (!id.isTextual() || id.asText().isBlank() || id.asText().length() > 96) throw invalid();
            ids.add(id.asText());
        }
        return ids;
    }

    // Only original, visible recipients can be addressed again. BCC is never exposed by forwarding.
    private List<String> targets(Envelope env, List<Delivery> recipients, Map<String,Actor> active, Actor me) {
        if (env.sent() || env.sourceId() != null || !"MAIL".equals(env.channel())) return List.of();
        return recipients.stream().filter(r -> !"BCC".equals(r.type())).map(Delivery::id)
            .filter(id -> allowed(me, active.get(id)) && allowed(active.get(env.sender()), active.get(id)))
            .toList();
    }

    private List<Message> mailbox(Actor me, Map<String,Actor> active, Set<String> docs, String filterId) {
        String seat = me.assignmentId();
        List<Envelope> emails = db.query("""
            SELECT m.*, r.recipient AS receiver, r.read_at
            FROM collab_message m LEFT JOIN collab_delivery r ON m.id=r.message_id AND r.recipient=?
            WHERE (m.sender=? OR r.recipient=?) AND (?='' OR m.id=?)
            ORDER BY m.created_at DESC, m.id DESC
            """, (rs,n) -> new Envelope(rs.getString("id"), rs.getString("sender"), rs.getString("channel"),
                rs.getString("subject"), rs.getString("contents"), rs.getString("document_id"),
                rs.getString("source_id"), rs.getTimestamp("created_at").toInstant().toString(),
                seat.equals(rs.getString("sender")), rs.getString("receiver") != null && rs.getTimestamp("read_at") == null),
            seat, seat, seat, filterId, filterId);
        Map<String,List<Delivery>> deliveries = new HashMap<>();
        db.query("""
            SELECT d.message_id, d.recipient, d.delivery_type FROM collab_delivery d
            JOIN collab_message m ON m.id=d.message_id
            WHERE (m.sender=? OR EXISTS (SELECT 1 FROM collab_delivery x
              WHERE x.message_id=d.message_id AND x.recipient=?)) AND (?='' OR m.id=?)
            ORDER BY d.recipient
            """, rs -> {
                deliveries.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                    .add(new Delivery(rs.getString(2), rs.getString(3)));
            }, seat, seat, filterId, filterId);
        List<Message> result = new ArrayList<>();
        for (Envelope env : emails) {
            Actor sender = active.get(env.sender());
            if (!env.sent() && !allowed(sender, me)) continue;
            if (env.documentId() != null && !docs.contains(env.documentId())) continue;
            if (env.sourceId() != null) {
                // Forwards have depth one. Losing access to the original invalidates the forwarded copy.
                if (mailbox(me, active, docs, env.sourceId()).isEmpty()) continue;
            }
            List<Delivery> recipients = deliveries.getOrDefault(env.id(), List.of());
            List<String> to = new ArrayList<>(), cc = new ArrayList<>(), bcc = new ArrayList<>();
            for (Delivery r : recipients) {
                if (!r.id().equals(seat) && !allowed(me, active.get(r.id()))) continue;
                if ("TO".equals(r.type())) to.add(r.id());
                if ("CC".equals(r.type())) cc.add(r.id());
                if ("BCC".equals(r.type()) && env.sent()) bcc.add(r.id());
            }
            result.add(new Message(env, to, cc, bcc, targets(env, recipients, active, me)));
        }
        return result;
    }

    private Message requireMessage(Actor me, String id, Map<String,Actor> active, Set<String> docs) {
        return mailbox(me, active, docs, id).stream().findFirst().orElseThrow(CollabService::denied);
    }

    private Object read(Actor me, JsonNode body) {
        fields(body, "id");
        String id = Inputs.text(body, "id", 64);
        Message item = requireMessage(me, id, directoryIndex(), documents(me).keySet());
        if (item.message().sent()) throw denied();
        db.update("UPDATE collab_delivery SET read_at=? WHERE message_id=? AND recipient=? AND read_at IS NULL",
            Timestamp.from(clock.instant()), id, me.assignmentId());
        return Map.of("id", id);
    }

    private Object send(Actor me, JsonNode body) {
        fields(body, "channel", "to", "cc", "bcc", "subject", "contents", "documentId", "sourceId");
        String channel = Inputs.text(body, "channel", 8);
        List<String> to = addresses(body, "to"), cc = addresses(body, "cc"), bcc = addresses(body, "bcc");
        boolean im = "IM".equals(channel);
        if ((!im && !"MAIL".equals(channel)) || to.isEmpty()) throw invalid();
        if (im && (to.size() != 1 || !cc.isEmpty() || !bcc.isEmpty() || body.has("subject") || body.has("sourceId")))
            throw invalid();
        if (!bcc.isEmpty() && !privileged(me)) throw denied();
        Map<String,Actor> active = directoryIndex();
        Map<String,String> dest = new LinkedHashMap<>();
        for (var set : Map.of("TO", to, "CC", cc, "BCC", bcc).entrySet()) {
            for (String seat : set.getValue()) {
                if (dest.putIfAbsent(seat, set.getKey()) != null || dest.size() > 100) throw invalid();
                Actor recipient = active.get(seat);
                if (!allowed(me, recipient)) throw denied();
                for (String other : dest.keySet()) {
                    if (!other.equals(seat) && !allowed(active.get(other), recipient)) throw denied();
                }
            }
        }
        String subject, contents, doc, source = null;
        Map<String,Document> docs = documents(me);
        if (body.has("sourceId")) {
            if (body.has("subject") || body.has("contents") || body.has("documentId")) throw invalid();
            source = Inputs.text(body, "sourceId", 64);
            Message origin = requireMessage(me, source, active, docs.keySet());
            if (!origin.forwardTargets().containsAll(dest.keySet())) throw denied();
            subject = origin.message().subject();
            contents = origin.message().contents();
            doc = origin.message().documentId();
        } else {
            subject = im ? "" : Inputs.text(body, "subject", 120);
            Inputs.text(body, "contents", 4000);
            contents = body.get("contents").textValue();
            if (contents == null || contents.length() > 4000) throw invalid();
            doc = body.has("documentId") ? Inputs.text(body, "documentId", 64) : null;
        }
        if (doc != null) {
            Document attachment = docs.get(doc);
            if (attachment == null || !"INTERNAL".equals(attachment.classification())) throw docDenied();
            for (String seat : dest.keySet()) {
                if (!me.deptId().equals(active.get(seat).deptId())) throw docDenied();
            }
        }
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO collab_message VALUES (?,?,?,?,?,?,?,?)",
            id, me.assignmentId(), channel, subject, contents, doc, source, Timestamp.from(clock.instant()));
        dest.forEach((recipient, type) -> db.update("INSERT INTO collab_delivery VALUES (?,?,?,NULL)", id, recipient, type));
        return Map.of("id", id);
    }

    public Map<String,Object> view(Actor actor) {
        return view(actor,null);
    }

    Map<String,Object> view(Actor actor,String scope) {
        Actor me = directory.require(actor.assignmentId());
        Map<String,Actor> active = directoryIndex();
        List<Contact> contacts = active.values().stream().filter(other -> allowed(me, other))
            .map(a -> new Contact(a.assignmentId(), a.name(), a.deptName()))
            .sorted(Comparator.comparing(Contact::id)).toList();
        Map<String,Document> docs = documents(me);
        List<Message> messages = mailbox(me, active, docs.keySet(), "");
        Map<String,Object> view = new LinkedHashMap<>();
        view.put("contacts", contacts);
        view.put("canBcc", privileged(me));
        view.put("documents", docs.values());
        lastPreview(me).ifPresent(p -> view.put("preview", p));
        view.put("messages", messages);
        view.put("unread", messages.stream().filter(m -> m.message().unread()).count());
        desk.addView(me, view,scope);
        return view;
    }
}
