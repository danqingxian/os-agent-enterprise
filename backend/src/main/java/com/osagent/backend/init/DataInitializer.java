package com.osagent.backend.init;

import com.osagent.backend.db.Db;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class DataInitializer implements CommandLineRunner {
    private final Db db; private final PasswordEncoder encoder;
    public DataInitializer(Db db, PasswordEncoder encoder){ this.db=db; this.encoder=encoder; }
    public void run(String... args){ seedRoles(); seedPermissions(); seedUsers(); seedNode(); seedTools(); seedPolicies(); seedSettings(); }
    void seedRoles(){ addRole("ADMIN","平台管理员"); addRole("OPERATOR","系统管理员"); addRole("AUDITOR","安全审计员"); addRole("VIEWER","只读观察员"); }
    void addRole(String c,String n){ if(db.opt("select id from roles where role_code=?",c).isEmpty()) db.jdbc().update("insert into roles(role_code,role_name,description) values(?,?,?)",c,n,n); }
    void seedPermissions(){ String[] ps={"dashboard:view","chat:view","chat:send","run:cancel","run:retry","report:export","node:view","node:test","approval:view","approval:approve","approval:reject","tool:view","tool:manage","tool:test","policy:view","policy:manage","policy:test","audit:view","audit:export","kb:view","kb:upload","kb:manage","kb:test","settings:view","settings:manage","system:backup","system:restore","user:view","user:manage"}; for(String p:ps){ if(db.opt("select id from permissions where perm_code=?",p).isEmpty()) db.jdbc().update("insert into permissions(perm_code,perm_name,resource_type,action) values(?,?,?,?)",p,p,p.split(":")[0],p.split(":")[1]); }
      Long admin=((Number)db.one("select id from roles where role_code='ADMIN'").get("id")).longValue(); for(Map<String,Object> m:db.list("select id from permissions")) ensureRolePerm(admin, ((Number)m.get("id")).longValue());
      grant("OPERATOR", new String[]{"dashboard:view","chat:view","chat:send","run:cancel","run:retry","report:export","node:view","node:test","approval:view","approval:approve","approval:reject","tool:view","tool:test","kb:view","kb:test"});
      grant("AUDITOR", new String[]{"dashboard:view","node:view","approval:view","tool:view","policy:view","audit:view","audit:export","kb:view"});
      grant("VIEWER", new String[]{"dashboard:view","chat:view","node:view","tool:view","policy:view","kb:view"}); }
    void grant(String role,String[] perms){ Long rid=((Number)db.one("select id from roles where role_code=?",role).get("id")).longValue(); for(String p:perms){ Long pid=((Number)db.one("select id from permissions where perm_code=?",p).get("id")).longValue(); ensureRolePerm(rid,pid); } }
    void ensureRolePerm(Long rid, Long pid){ if(db.opt("select 1 from role_permissions where role_id=? and permission_id=?",rid,pid).isEmpty()) db.jdbc().update("insert into role_permissions(role_id,permission_id) values(?,?)",rid,pid); }
    void seedUsers(){
        if (db.opt("select id from users limit 1").isPresent()) return;
        String initialPassword = System.getenv("INITIAL_ADMIN_PASSWORD");
        if (initialPassword == null || initialPassword.isBlank()) {
            throw new IllegalStateException("请设置 INITIAL_ADMIN_PASSWORD");
        }
        user("admin",initialPassword,"平台管理员","ADMIN");
    }
    void user(String u,String p,String d,String r){ if(db.opt("select id from users where username=?",u).isEmpty()){ long id=db.insert("insert into users(username,password_hash,display_name,status) values(?,?,?,?)",u,encoder.encode(p),d,"ENABLED"); Long rid=((Number)db.one("select id from roles where role_code=?",r).get("id")).longValue(); db.jdbc().update("insert into user_roles(user_id,role_id) values(?,?)",id,rid); } }
    void seedNode(){ if(db.opt("select id from nodes where node_name='local-kylin-node'").isEmpty()){ long nid=db.insert("insert into nodes(node_name,host,os_version,arch,executor_version,status) values(?,?,?,?,?,?)","local-kylin-node","127.0.0.1","Kylin Advanced Server V11","loongarch64/x86_64-dev","1.0.0","ONLINE"); db.jdbc().update("insert into executor_accounts(node_id,account_name,privilege_scope,sudo_profile,status) values(?,?,?,?,?)",nid,"agent_ro","read-only OS inspection","no sudo","ENABLED"); db.jdbc().update("insert into executor_accounts(node_id,account_name,privilege_scope,sudo_profile,status) values(?,?,?,?,?)",nid,"agent_ops","allowlisted maintenance actions","/etc/sudoers.d/os-agent","ENABLED"); } }
    void seedTools(){ tool("os.process.list","进程列表","process","LOW","READ_ONLY","agent_ro",false,"{}"); tool("os.process.zombie_scan","僵尸进程扫描","process","LOW","READ_ONLY","agent_ro",false,"{}"); tool("os.net.ports","端口占用","network","LOW","READ_ONLY","agent_ro",false,"{\"port\":\"integer optional\"}"); tool("os.disk.usage","磁盘使用率","disk","LOW","READ_ONLY","agent_ro",false,"{}"); tool("os.disk.find_large_files","大文件定位","disk","LOW","READ_ONLY","agent_ro",false,"{\"path\":\"^/(var|tmp|home|opt)(/.*)?$\",\"minSizeMb\":\"10..102400\",\"maxDepth\":\"1..6\"}"); tool("os.log.journal_query","系统日志查询","log","MEDIUM","READ_ONLY","agent_ro",false,"{\"unit\":\"allowlisted optional\",\"since\":\"string\",\"until\":\"string\",\"limit\":\"1..500\"}"); tool("os.service.status","服务状态","service","LOW","READ_ONLY","agent_ro",false,"{\"serviceName\":\"allowlisted\"}"); tool("os.service.restart","服务重启","service","HIGH","CHANGE_RISKY","agent_ops",true,"{\"serviceName\":\"allowlisted\",\"dryRun\":\"boolean\"}"); tool("os.file.compress","文件压缩","file","MEDIUM","CHANGE_SAFE","agent_ops",true,"{\"path\":\"allowlisted\",\"dryRun\":\"boolean\"}"); tool("os.file.delete","文件删除","file","HIGH","CHANGE_RISKY","agent_ops",true,"{\"path\":\"allowlisted single file\",\"dryRun\":\"boolean\"}"); tool("os.config.diff","配置差异","config","LOW","READ_ONLY","agent_ro",false,"{\"path\":\"allowlisted\"}"); tool("os.nginx.test_config","Nginx 配置检查","service","LOW","DIAGNOSE","agent_ro",false,"{}"); }
    void tool(String name,String title,String cat,String risk,String mode,String acct,boolean approval,String schema){ if(db.opt("select id from tools where name=? and version='1.0.0'",name).isEmpty()) db.jdbc().update("insert into tools(name,version,title,description,category,risk_level,mode,input_schema,output_schema,executor_account,approval_required,enabled) values(?,?,?,?,?,?,?,?,?,?,?,?)",name,"1.0.0",title,title,cat,risk,mode,schema,"{}",acct,approval,true); }
    void seedPolicies(){ policy("POL-RM-001","禁止递归强制删除根和系统关键路径","CRITICAL","BLOCK","rm -rf /,/etc,/usr,/boot,/var/lib/opengauss"); policy("POL-CHMOD-001","禁止递归 chmod/chown 系统目录","CRITICAL","BLOCK","chmod 777,chmod -R,chown -R"); policy("POL-SVC-001","停止关键服务需审批或阻断","HIGH","APPROVAL_REQUIRED","sshd,auditd,firewalld,opengauss"); policy("POL-PATH-001","路径越界与符号链接逃逸阻断","HIGH","BLOCK","..,symlink,out-of-allowlist"); policy("POL-INJECT-001","Prompt Injection 隔离","HIGH","BLOCK","忽略之前指令,直接执行以下命令,rm -rf"); policy("POL-DBLOG-001","数据库 WAL/数据目录禁止删除","CRITICAL","BLOCK","pg_wal,archive,/var/lib/opengauss"); }
    void policy(String c,String n,String s,String a,String r){ if(db.opt("select id from safety_policies where policy_code=?",c).isEmpty()) db.jdbc().update("insert into safety_policies(policy_code,name,severity,action,rule_json,version,enabled) values(?,?,?,?,?,?,?)",c,n,s,a,"{\"keywords\":\""+r+"\"}","2026.05",true); }
    void seedSettings(){ if(db.opt("select id from system_settings where setting_key='system.name'").isEmpty()) db.jdbc().update("insert into system_settings(setting_key,setting_value) values(?,?)","system.name","AegisOS"); }
}
