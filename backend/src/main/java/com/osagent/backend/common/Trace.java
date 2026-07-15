package com.osagent.backend.common;
import java.util.UUID;
public class Trace {
    private static final ThreadLocal<String> TRACE = ThreadLocal.withInitial(() -> UUID.randomUUID().toString().replace("-", ""));
    public static String traceId() { return TRACE.get(); }
    public static void set(String id) { TRACE.set(id); }
}
