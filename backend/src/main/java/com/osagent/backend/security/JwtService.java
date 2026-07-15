package com.osagent.backend.security;

import com.osagent.backend.common.Jsons;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Service
public class JwtService {
    @Value("${app.jwt.secret}") private String secret;
    @Value("${app.jwt.ttl-minutes}") private long ttlMinutes;
    public String issue(Long userId, String username, List<String> roles, List<String> perms) {
        Map<String,Object> header = Map.of("alg","HS256","typ","JWT");
        Map<String,Object> payload = new LinkedHashMap<>();
        payload.put("sub", String.valueOf(userId)); payload.put("username", username); payload.put("roles", roles); payload.put("perms", perms);
        payload.put("exp", Instant.now().plusSeconds(ttlMinutes*60).getEpochSecond());
        String h=b64(Jsons.toJson(header)); String p=b64(Jsons.toJson(payload)); String sig=sign(h+"."+p); return h+"."+p+"."+sig;
    }
    public Map<String,Object> verify(String token) {
        String[] arr = token.split("\\."); if(arr.length!=3) throw new SecurityException("invalid token");
        if(!sign(arr[0]+"."+arr[1]).equals(arr[2])) throw new SecurityException("bad signature");
        String json = new String(Base64.getUrlDecoder().decode(arr[1]), StandardCharsets.UTF_8);
        Map<String,Object> m = Jsons.map(json); Number exp=(Number)m.get("exp"); if(exp.longValue()<Instant.now().getEpochSecond()) throw new SecurityException("token expired"); return m;
    }
    private String b64(String s){ return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8)); }
    private String sign(String s){ try{ Mac mac=Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256")); return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(s.getBytes(StandardCharsets.UTF_8))); }catch(Exception e){ throw new IllegalStateException(e); } }
}
