package com.osagent.backend.common;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
public class Jsons {
    public static final ObjectMapper MAPPER = new ObjectMapper();
    public static String toJson(Object obj) { try { return MAPPER.writeValueAsString(obj); } catch (Exception e) { throw new IllegalStateException(e); } }
    public static Map<String,Object> map(String json) { try { if(json==null||json.isBlank()) return new LinkedHashMap<>(); return MAPPER.readValue(json, new TypeReference<>(){}); } catch (Exception e) { return new LinkedHashMap<>(); } }
    public static List<Map<String,Object>> list(String json) { try { if(json==null||json.isBlank()) return new ArrayList<>(); return MAPPER.readValue(json, new TypeReference<>(){}); } catch (Exception e) { return new ArrayList<>(); } }
}
