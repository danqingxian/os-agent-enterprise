package com.osagent.backend.service;
import com.osagent.backend.db.Db;
import com.osagent.backend.dto.Requests.*;
import com.osagent.backend.security.JwtService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class UserService {
    private final Db db; private final PasswordEncoder encoder; private final JwtService jwt;
    public UserService(Db db, PasswordEncoder encoder, JwtService jwt){this.db=db;this.encoder=encoder;this.jwt=jwt;}
    public LoginResponse login(LoginRequest req){ Map<String,Object> u=db.opt("select * from users where username=? and status='ENABLED'",req.username()).orElseThrow(()->new SecurityException("用户名或密码错误")); if(!encoder.matches(req.password(),String.valueOf(u.get("password_hash")))) throw new SecurityException("用户名或密码错误"); Long id=((Number)u.get("id")).longValue(); List<String> roles=roles(id); List<String> perms=perms(id); db.jdbc().update("update users set last_login_at=current_timestamp where id=?",id); return new LoginResponse(jwt.issue(id,req.username(),roles,perms),id,req.username(),String.valueOf(u.get("display_name")),roles,perms); }
    public List<String> roles(Long uid){ return db.list("select r.role_code from roles r join user_roles ur on ur.role_id=r.id where ur.user_id=?",uid).stream().map(m->String.valueOf(m.get("role_code"))).toList(); }
    public List<String> perms(Long uid){ return db.list("select distinct p.perm_code from permissions p join role_permissions rp on rp.permission_id=p.id join user_roles ur on ur.role_id=rp.role_id where ur.user_id=?",uid).stream().map(m->String.valueOf(m.get("perm_code"))).toList(); }
    public List<Map<String,Object>> users(){ return db.list("select id,username,display_name,status,last_login_at,created_at from users order by id"); }
    public Map<String,Object> create(CreateUserRequest r){ if(db.opt("select id from users where username=?",r.username()).isPresent()) throw new IllegalArgumentException("用户已存在"); long id=db.insert("insert into users(username,password_hash,display_name,status) values(?,?,?,?)",r.username(),encoder.encode(r.password()),r.displayName(),"ENABLED"); if(r.roles()!=null) for(String role:r.roles()){ Long rid=((Number)db.one("select id from roles where role_code=?",role).get("id")).longValue(); db.jdbc().update("insert into user_roles(user_id,role_id) values(?,?)",id,rid); } return db.one("select id,username,display_name,status from users where id=?",id); }
    public Map<String,Object> update(Map<String,Object> body){ Long id=((Number)body.get("id")).longValue(); String name=(String)body.get("name"); String role=(String)body.get("role"); String email=(String)body.get("email"); String phone=(String)body.get("phone"); db.jdbc().update("update users set display_name=? where id=?",name,id); if(role!=null){ db.jdbc().update("delete from user_roles where user_id=?",id); Long rid=((Number)db.one("select id from roles where role_code=?",role).get("id")).longValue(); db.jdbc().update("insert into user_roles(user_id,role_id) values(?,?)",id,rid); } return db.one("select id,username,display_name,status from users where id=?",id); }
    public void delete(Long id){ db.jdbc().update("delete from user_roles where user_id=?",id); db.jdbc().update("delete from users where id=?",id); }
    public Map<String,Object> toggle(Long id){ Map<String,Object> u=db.one("select status from users where id=?",id); String newStatus="ENABLED".equals(u.get("status"))?"DISABLED":"ENABLED"; db.jdbc().update("update users set status=? where id=?",newStatus,id); return Map.of("id",id,"status",newStatus); }
}
