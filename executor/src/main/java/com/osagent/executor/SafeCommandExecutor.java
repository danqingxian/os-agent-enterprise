package com.osagent.executor;
import org.springframework.beans.factory.annotation.Value;import org.springframework.stereotype.Service;import java.io.*;import java.nio.charset.StandardCharsets;import java.nio.file.*;import java.time.Instant;import java.util.*;import java.util.concurrent.*;
@Service
public class SafeCommandExecutor {
 @Value("${executor.allow-write:false}") boolean allowWrite;
 private static final List<String> ALLOWED_ROOTS=List.of("/var/log","/var/tmp","/tmp","/opt/os-agent","/home");
 private static final List<String> ALLOWED_SERVICES=List.of("nginx","redis","opengauss","os-agent-backend","os-agent-executor");
 public ToolCallResponse execute(ToolCallRequest r){
   long start=System.currentTimeMillis();
   // 审批通过后携带 executionToken 时，允许写操作
   boolean canWrite = allowWrite || (r.executionToken() != null && !r.executionToken().isBlank());
   try{
     List<String> cmd=build(r.toolName(), r.args()==null?Map.of():r.args(), canWrite, r.template());
     if(Boolean.TRUE.equals((r.args()==null?Map.of():r.args()).get("dryRun"))) return new ToolCallResponse("DRY_RUN",0,String.join(" ",cmd),"",System.currentTimeMillis()-start,Map.of("command",cmd,"dryRun",true));
     ProcessBuilder pb=new ProcessBuilder(cmd); pb.redirectErrorStream(false); Process p=pb.start(); boolean ok=p.waitFor(30,TimeUnit.SECONDS); if(!ok){ p.destroyForcibly(); return new ToolCallResponse("TIMEOUT",124,"","timeout",System.currentTimeMillis()-start,Map.of()); } String out=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8); String err=new String(p.getErrorStream().readAllBytes(),StandardCharsets.UTF_8); return new ToolCallResponse(p.exitValue()==0?"SUCCESS":"FAILED",p.exitValue(),limit(out),limit(err),System.currentTimeMillis()-start,normalize(r.toolName(),out));
   }catch(Exception e){ return new ToolCallResponse("FAILED",1,"",e.getMessage(),System.currentTimeMillis()-start,Map.of("error",e.getMessage())); }
 }
 private List<String> build(String tool,Map<String,Object> args,boolean canWrite,String template){ return switch(tool){
  case "os.process.list" -> List.of("/bin/ps","-eo","pid,ppid,user,stat,pcpu,pmem,cmd","--sort=-pcpu");
  case "os.process.zombie_scan" -> List.of("/bin/ps","-eo","pid,ppid,user,stat,cmd");
  case "os.net.ports" -> Files.exists(Path.of("/usr/bin/ss"))?List.of("/usr/bin/ss","-lntup"):List.of("/bin/netstat","-lntup");
  case "os.disk.usage" -> List.of("/bin/df","-h");
  case "os.disk.find_large_files" -> findCmd(args);
  case "os.log.journal_query" -> journal(args);
  case "os.service.status" -> service("status",args);
  case "os.service.restart" -> { if(!canWrite) yield dryBlocked("写操作未开启 EXECUTOR_ALLOW_WRITE=true"); yield service("restart",args); }
  case "os.file.compress" -> { if(!canWrite) yield dryBlocked("写操作未开启 EXECUTOR_ALLOW_WRITE=true"); yield List.of("/bin/gzip","-k",safePath(String.valueOf(args.get("path")))); }
  case "os.file.delete" -> { if(!canWrite) yield dryBlocked("写操作未开启 EXECUTOR_ALLOW_WRITE=true"); yield List.of("/bin/rm","--",safePath(String.valueOf(args.get("path")))); }
  case "os.config.diff" -> List.of("/usr/bin/stat",safePath(String.valueOf(args.getOrDefault("path","/etc/nginx/nginx.conf"))));
  case "os.nginx.test_config" -> List.of("/usr/sbin/nginx","-t");
  default -> { if(template!=null&&!template.isBlank()) yield fromTemplate(template,args); throw new IllegalArgumentException("unregistered tool: "+tool); }}; }
 private List<String> dryBlocked(String msg){ return List.of("/bin/echo",msg); }
 /** 从命令模板生成执行命令，替换 {argName} 占位符 */
 private List<String> fromTemplate(String tpl, Map<String,Object> args) {
   String cmd = tpl;
   // 替换 {key} 占位符为对应的参数值
   for (Map.Entry<String,Object> e : args.entrySet()) {
     cmd = cmd.replace("{" + e.getKey() + "}", String.valueOf(e.getValue()));
   }
   // 检查是否有未替换的占位符，用空字符串填充
   cmd = cmd.replaceAll("\\{[^}]+}", "");
   return List.of("/bin/sh", "-c", cmd);
 }
 private List<String> findCmd(Map<String,Object> a){ String p=safePath(String.valueOf(a.getOrDefault("path","/var/log"))); int min=toInt(a.getOrDefault("minSizeMb",100),10,102400); int depth=toInt(a.getOrDefault("maxDepth",4),1,6); return List.of("/usr/bin/find",p,"-maxdepth",String.valueOf(depth),"-type","f","-size","+"+min+"M","-printf","%p\\t%s\\n"); }
 private List<String> journal(Map<String,Object> a){ List<String> c=new ArrayList<>(List.of("/usr/bin/journalctl","--no-pager","-n",String.valueOf(toInt(a.getOrDefault("limit",100),1,500)))); if(a.get("unit")!=null)c.addAll(List.of("-u",String.valueOf(a.get("unit")))); return c; }
 private List<String> service(String action,Map<String,Object> a){ String s=String.valueOf(a.getOrDefault("serviceName","nginx")); if(!ALLOWED_SERVICES.contains(s)) throw new SecurityException("service not allowed: "+s); return List.of("/bin/systemctl",action,s); }
 private String safePath(String p){ try{ Path real=Path.of(p).normalize().toAbsolutePath(); String s=real.toString(); if(s.contains("..")||ALLOWED_ROOTS.stream().noneMatch(s::startsWith)||s.contains("/var/lib/opengauss")||s.contains("pg_wal")) throw new SecurityException("path not allowed: "+p); return s; }catch(RuntimeException e){throw e;}catch(Exception e){throw new SecurityException("bad path");} }
 private int toInt(Object o,int min,int max){ int v=Integer.parseInt(String.valueOf(o)); if(v<min||v>max) throw new IllegalArgumentException("out of range"); return v; }
 private String limit(String s){ return s==null?"":(s.length()>65536?s.substring(0,65536):s); }
 private Map<String,Object> normalize(String tool,String out){ return Map.of("tool",tool,"sample",limit(out),"collectedAt", java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).toString()); }
}
