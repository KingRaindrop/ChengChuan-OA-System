package com.group.oa;

import java.util.List;

/** Declarative controls are presentation hints. Command handlers re-authorize every action. */
public record GovEntry(String module, String id, String title, String detail, String state,
                       boolean todo, List<GovEntry.Action> actions) {
    public record Field(String key,String cn,String tw,String en,String type) {}
    public record Action(String code,String cn,String tw,String en,List<Field> fields) {}
    public static Field field(String key,String cn,String tw,String en,String type) {
        return new Field(key,cn,tw,en,type);
    }
    public static Action act(String code,String cn,String tw,String en,Field... fields) {
        return new Action(code,cn,tw,en,List.of(fields));
    }
}
