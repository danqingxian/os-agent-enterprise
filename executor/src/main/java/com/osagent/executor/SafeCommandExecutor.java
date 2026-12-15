package com.osagent.executor;import com.fasterxml.jackson.databind.ObjectMapper;import jakarta.annotation.PostConstruct;import org.springframework.beans.factory.annotation.Value;import org.springframework.stereotype.Service;import java.io.*;import java.lang.management.ManagementFactory;import java.net.InetAddress;import java.nio.charset.StandardCharsets;import java.nio.file.*;import java.nio.file.attribute.BasicFileAttributes;import java.nio.file.attribute.PosixFilePermissions;import java.time.Instant;import java.util.*;import java.util.concurrent.*;import java.util.zip.GZIPOutputStream;
import javax.xml.parsers.DocumentBuilder;import javax.xml.parsers.DocumentBuilderFactory;
@Service
public class SafeCommandExecutor {
 private final ExecutionTokenVerifier tokens;
 public SafeCommandExecutor(ExecutionTokenVerifier tokens){
   this.tokens=tokens;
 }
 @Value("${executor.qemu-view:false}") boolean qemuView;
 @Value("${executor.workdir:/var/lib/os-agent}") String workdir;
 /** 可被管理的 systemd 单元：由 EXECUTOR_ALLOWED_UNITS 注入，与 deploy.conf 的 ALLOW_UNITS
  *  以及 /etc/sudoers.d/os-agent 同源。应用层允许集合必须等于 OS 层允许集合，
  *  否则会出现"应用以为能做、内核不允许"的漂移（历史上就是裸名 vs .service 导致重启必失败）。 */
 @Value("${executor.allowed-units:nginx.service os-agent-backend.service os-agent-executor.service}") String allowedUnitsRaw;
 /** 特权动作代理（actiond）地址。配置后本进程可完全无特权运行（NoNewPrivileges=true、无 sudo），
  *  所有需要提权的动作交由 actiond 以受限维护账户执行；留空则退回本进程自身的 sudo 白名单。 */
 @Value("${executor.actiond-url:}") String actiondUrl;
 private static final List<String> ALLOWED_ROOTS=List.of("/var/log","/var/tmp","/tmp","/opt/os-agent","/home");
 /** 路径校验/文件不存在时的纠偏提示：引导 LLM 用 locate 重新定位并逐字使用绝对路径，避免"简化目录/猜测路径"导致的反复失败 */
 private static final String PATH_HINT="。若该路径来自推测或简化，请先用 os.file.locate 定位该文件，并逐字使用其返回的绝对路径（严禁省略目录、简化前缀或按经验猜测路径）";
 /** 动态白名单持久化文件：用户可通过管理接口增删，运行时立即生效，重启后保留 */
 private Path whitelistFile(){ return Path.of(workdir,"whitelist.json"); }
 /** bind mount 别名映射：目标挂载点 -> 基准挂载点（如 /root -> /data/root、/home -> /data/home）。
  *  用于路径白名单校验时做等价归一化，避免 bind mount 的别名路径（/root）无法匹配规范路径（/data/root） */
 private volatile Map<String,String> bindAliases=Map.of();
 private final ObjectMapper mapper=new ObjectMapper();
 /** 动态白名单：path -> 规则(read/write)，启动时从 WL_FILE 加载，变更即持久化 */
 private final ConcurrentHashMap<String,WlRule> dynamicWhitelist=new ConcurrentHashMap<>();
 /** 动态白名单规则：read 允许只读访问（locate/stat/read/diff），write 允许写操作（apply/restore/delete/compress） */
 public record WlRule(String path,boolean read,boolean write){}
 @PostConstruct void loadWhitelist(){
   try{
     Path file=whitelistFile();
     if(Files.exists(file)){
       List<?> list=mapper.readValue(file.toFile(),List.class);
       for(Object o:list){
         if(o instanceof Map<?,?> m){
           String p=String.valueOf(m.get("path"));
           if(p==null||p.isBlank()) continue;
           boolean read=!Boolean.FALSE.equals(m.get("read"));
           boolean write=Boolean.TRUE.equals(m.get("write"));
           dynamicWhitelist.put(Path.of(p).normalize().toAbsolutePath().toString(),new WlRule(Path.of(p).normalize().toAbsolutePath().toString(),read,write));
         }
       }
     }
   }catch(Exception e){ System.err.println("[whitelist] 加载失败: "+e.getMessage()); }
 }
 private void persistWhitelist(){
   try{
     Path file=whitelistFile();
     Files.createDirectories(file.getParent());
     List<Map<String,Object>> out=new ArrayList<>();
     for(WlRule r:dynamicWhitelist.values()) out.add(Map.of("path",r.path(),"read",r.read(),"write",r.write()));
     mapper.writerWithDefaultPrettyPrinter().writeValue(file.toFile(),out);
   }catch(Exception e){ throw new IllegalStateException("whitelist 持久化失败: "+e.getMessage()); }
 }
 /** 解析 /proc/self/mountinfo：找出同一设备上"基准挂载点(root=/) + 子目录别名挂载点"的 bind 关系，建立 别名->基准 映射 */
 @PostConstruct void loadBindAliases(){
   try{
     Map<String,List<String[]>> bySource=new HashMap<>();
     for(String line:Files.readAllLines(Path.of("/proc/self/mountinfo"))){
       String[] f=line.split(" ");
       if(f.length<10) continue;
       String source=f[9];
       if(!source.startsWith("/dev/")) continue;
       String root=unescape(f[3]);
       String mp=unescape(f[4]);
       bySource.computeIfAbsent(source,k->new ArrayList<>()).add(new String[]{root,mp});
     }
     Map<String,String> aliases=new HashMap<>();
     for(Map.Entry<String,List<String[]>> e:bySource.entrySet()){
       String base=null;
       for(String[] r:e.getValue()) if("/".equals(r[0])){ base=r[1]; break; }
       if(base==null) continue;
       for(String[] r:e.getValue()){
         if("/".equals(r[0])) continue;
         if(r[0].startsWith("/") && r[1].startsWith("/")) aliases.put(r[1], base+r[0]);
       }
     }
     bindAliases=aliases;
     System.err.println("[whitelist] bind 别名映射: "+aliases);
   }catch(Exception e){ System.err.println("[whitelist] bind 别名解析失败: "+e.getMessage()); }
 }
 private static String unescape(String s){
   return s.replace("\\040"," ").replace("\\011","\t").replace("\\012","\n").replace("\\134","\\");
 }
 /** 路径等价归一化：把 bind 别名（/root、/home）映射到基准路径（/data/root、/data/home），供白名单前缀匹配使用 */
 private String canonicalPath(String s){
   if(s==null) return "";
   for(Map.Entry<String,String> e:bindAliases.entrySet()){
     String t=e.getKey();
     if(s.equals(t)) return e.getValue();
     if(s.startsWith(t+"/")) return e.getValue()+s.substring(t.length());
   }
   return s;
 }
  static boolean pathWithin(String candidate,String root){
    try{
      return Path.of(candidate).normalize().toAbsolutePath()
          .startsWith(Path.of(root).normalize().toAbsolutePath());
    }catch(Exception e){ return false; }
  }
  static boolean sensitivePath(String candidate){
    String s=String.valueOf(candidate).replace('\\','/').toLowerCase(Locale.ROOT);
    if(s.equals("/etc/shadow")||s.equals("/etc/gshadow")||s.equals("/etc/sudoers")) return true;
    String name=s.substring(s.lastIndexOf('/')+1);
    return (s.startsWith("/etc/ssh/")&&name.startsWith("ssh_host_")&&name.endsWith("_key"))
        ||name.endsWith(".pem")||name.endsWith(".key")||name.endsWith(".p12")||name.endsWith(".pfx");
  }
 private boolean dynamicReadOk(String s){ String cs=canonicalPath(logicalPath(s)); return dynamicWhitelist.values().stream().anyMatch(r->r.read()&&pathWithin(cs,canonicalPath(logicalPath(r.path())))); }
 private boolean dynamicWriteOk(String s){ String cs=canonicalPath(logicalPath(s)); return dynamicWhitelist.values().stream().anyMatch(r->r.write()&&pathWithin(cs,canonicalPath(logicalPath(r.path())))); }
 /** 查询动态白名单（管理接口用） */
 public Map<String,Object> whitelistList(){
   List<Map<String,Object>> dyn=new ArrayList<>();
   for(WlRule r:dynamicWhitelist.values()) dyn.add(Map.of("path",r.path(),"read",r.read(),"write",r.write()));
   dyn.sort((a,b)->String.valueOf(a.get("path")).compareTo(String.valueOf(b.get("path"))));
   return Map.of(
     "builtin",Map.of(
       "readRoots",ALLOWED_ROOTS,
       "locateRoots",READ_ROOTS,
       "configPaths",configPaths()),
     "dynamic",dyn);
 }
 /** 内置可配置文件的真实路径列表（供前端/LLM 展示）：Maven settings.xml 按实际安装目录动态收集，避免用带 * 的模糊串误导智能体 */
 private List<String> configPaths(){
   List<String> paths=new ArrayList<>(List.of("/etc/nginx","/etc/ssh","/etc/redis","/etc/security","/etc/opengauss","/opt/os-agent","/etc/sysctl.conf","/etc/profile","/etc/bashrc","/etc/environment"));
   List<String> bases=new ArrayList<>(List.of("/usr/local","/opt","/usr/share"));
   if(isQemuView()){
     bases.add("/proc/1/root/usr/local");
     bases.add("/proc/1/root/opt");
     bases.add("/proc/1/root/usr/share");
     bases.add("/opt/loongarch-rootfs/usr/local");
     bases.add("/opt/loongarch-rootfs/opt");
     bases.add("/opt/loongarch-rootfs/usr/share");
   }
   for(String base:bases){
     try(var stream=Files.list(Path.of(base))){
       stream.map(Path::toString).filter(s->s.matches(base+"/maven[^/]*")||s.matches(base+"/apache-maven[^/]*")).forEach(dir->{
         String f=dir+"/conf/settings.xml";
         if(Files.exists(Path.of(f))) paths.add(f.startsWith("/proc/1/root")?f.substring("/proc/1/root".length()):f);
       });
     }catch(Exception ignored){}
   }
   paths.add(Path.of(System.getProperty("user.home"),".m2","settings.xml").toString());
   paths.add("/root/.m2/settings.xml");
   return paths;
 }
 /** 添加动态白名单：read 默认开启，write 需显式指定（写权限更敏感） */
public Map<String,Object> whitelistAdd(String path,boolean write){
  if(path==null||path.isBlank()) throw new IllegalArgumentException("path required");
  String s=logicalPath(path);
  if(s.isBlank()||s.equals("/")||s.contains("..")) throw new SecurityException("bad path: "+path);
  dynamicWhitelist.put(s,new WlRule(s,true,write));
  persistWhitelist();
  return Map.of("added",s,"write",write,"count",dynamicWhitelist.size());
}
public Map<String,Object> whitelistRemove(String path){
  if(path==null||path.isBlank()) throw new IllegalArgumentException("path required");
  String s=logicalPath(path);
  WlRule removed=dynamicWhitelist.remove(s);
  String raw=Path.of(path).normalize().toAbsolutePath().toString();
  if(!raw.equals(s)) dynamicWhitelist.remove(raw);
  persistWhitelist();
  return Map.of("removed",s,"existed",removed!=null,"count",dynamicWhitelist.size());
}
public ToolCallResponse execute(ToolCallRequest r){
  long start=System.currentTimeMillis();
  // 只有 Backend 签发、未过期、绑定「本次 runId + 本工具 + 本次参数」且未被用过的一次性票据才放行状态变更。
  String reject = tokens.check(r.executionToken(), r.runId(), r.toolName(), r.args());
  lastTokenReject.set(reject);
  boolean canWrite = reject == null;
  try{
    Map<String,Object> args=r.args()==null?Map.of():r.args();
    ToolCallResponse javaRes=runJavaTool(r,args,canWrite,start);
    if(javaRes!=null) return javaRes;
    List<String> cmd=build(r.toolName(), args, canWrite, r.template());
    if(Boolean.TRUE.equals(args.get("dryRun"))) return new ToolCallResponse("DRY_RUN",0,String.join(" ",cmd),"",System.currentTimeMillis()-start,Map.of("command",cmd,"dryRun",true));
    // QEMU 用户态模拟下本 JVM 无法 spawn 子进程（spawn helper exit 127）：
    // 所有命令类工具（含未注册 Java 实现的模板工具 / composite 中非 Java 子工具）统一由宿主机原生 tool-proxy 代执行，
    // 避免 system_health 等工具在模拟环境里因"命令/执行程序找不到"直接失败
    if (isQemuView()) {
      return proxyCall(r.toolName(), args, start, cmd);
    }
    ProcessBuilder pb=new ProcessBuilder(cmd); pb.redirectErrorStream(false); Process p=pb.start(); boolean ok=p.waitFor(30,TimeUnit.SECONDS); if(!ok){ p.destroyForcibly(); return new ToolCallResponse("TIMEOUT",124,"","timeout",System.currentTimeMillis()-start,Map.of()); } String out=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8); String err=new String(p.getErrorStream().readAllBytes(),StandardCharsets.UTF_8); int code=p.exitValue(); // diff 退出码 1 表示存在差异，属正常结果而非失败
    boolean success=code==0 || ("os.file.diff".equals(r.toolName()) && code==1);
    return new ToolCallResponse(success?"SUCCESS":"FAILED",code,limit(out),limit(err),System.currentTimeMillis()-start,normalize(r.toolName(),out));
   }catch(Exception e){ return new ToolCallResponse("FAILED",1,"",e.getMessage(),System.currentTimeMillis()-start,Map.of("error",e.getMessage())); }
 }
private ToolCallResponse runJavaTool(ToolCallRequest r, Map<String,Object> a, boolean canWrite, long start){
  return switch(r.toolName()){
    case "os.file.locate" -> locateJava(r,a,start);
    case "os.process.list" -> processListJava(false,start);
    case "os.process.zombie_scan" -> processListJava(true,start);
    case "os.net.ports" -> netPortsJava(start);
    case "os.disk.usage" -> diskUsageJava(start);
    case "os.log.journal_query" -> journalJava(a,start);
    case "os.service.status" -> serviceStatusJava(a,start);
    case "os.file.compress" -> compressJava(a,canWrite,start);
    case "os.file.delete" -> deleteJava(r,a,canWrite,start);
    case "os.file.copy" -> copyJava(a,canWrite,start);
    case "os.file.openby" -> openByJava(a,start);
    case "os.file.rmtree" -> rmtreeJava(a,canWrite,start);
    case "os.file.write" -> writeFileJava(a,canWrite,start);
    case "os.file.edit" -> editJava(a,canWrite,start);
    case "os.bin.which" -> whichJava(a,start);
    case "os.sys.memory" -> memoryJava(start);
    case "os.env.get" -> envJava(a,start);
    case "os.config.apply" -> applyJava(a,canWrite,start);
    case "os.config.replace" -> replaceJava(a,canWrite,start);
    case "os.config.validate" -> validateJava(a,start);
    case "os.config.restore" -> restoreJava(a,canWrite,start);
    case "os.file.read" -> readJava(a,start);
    case "os.file.info" -> infoJava(a,start);
    case "os.file.list" -> listJava(a,start);
    case "os.file.du" -> duJava(a,start);
    case "os.file.diff","os.config.diff" -> diffJava(r.toolName(),a,start);
    case "os.disk.find_large_files" -> findLargeJava(a,start);
    case "os.system.users" -> usersJava(start);
    case "os.nginx.test_config" -> nginxTestJava(r,start);
    case "os.service.restart" -> serviceRestartJava(r, a, canWrite, start);
    case "os.pkg.install" -> pkgInstallTicketJava(a, start);
    default -> compositeToolJava(r,a,canWrite,start);
  };
}
private ToolCallResponse packageInstallGate(Map<String,Object> a, boolean canWrite, long start){
  if(Boolean.TRUE.equals(a.get("dryRun")) || canWrite) return null;
  return dryBlockedResponse("os.pkg.install", start);
}
/** 服务重启（os.service.restart）：QEMU 模拟进程无法 spawn 子进程，由宿主机 tool-proxy 执行
 *  （proxy 内先 nginx -t 校验再重启，避免带病配置导致服务起不来） */
private ToolCallResponse serviceRestartJava(ToolCallRequest r, Map<String,Object> a, boolean canWrite, long start){
  String unit = allowedUnit(String.valueOf(a.getOrDefault("serviceName", "nginx")));
  if (Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.service.restart","systemctl restart "+unit,start);
  if (!canWrite) return dryBlockedResponse("os.service.restart", start);
  if (!isQemuView()) {
    // 单元名带 .service 全名：sudoers/polkit 是逐字匹配，裸名不会命中白名单
    return privileged("service.restart", Map.of("unit", unit),
      List.of("/usr/bin/sudo", "-n", "/usr/bin/systemctl", "restart", unit),
      "os.service.restart", a, r.executionToken(), start);
  }
  return proxyCall("os.service.restart", Map.of("serviceName", unitBase(unit)), start);
}
/** 组合工具（MCP 插件化）：template 为 JSON 定义 {"composite":[{"tool":"...","args":{...}},...]}，
 *  依次执行子工具并聚合结果。可注册"封装多个运维动作"的组合型工具，一次调用完成复杂任务。
 *  若 template 不是组合定义则返回 null（走命令模板兜底）。 */
private ToolCallResponse compositeToolJava(ToolCallRequest r, Map<String,Object> a, boolean canWrite, long start){
  String tpl = r.template();
  if (tpl == null || tpl.isBlank()) return null;
  String trimmedTemplate = tpl.trim();
  if (!trimmedTemplate.startsWith("{") || !trimmedTemplate.contains("\"composite\"")) return null;
  List<Map<String,Object>> steps;
  try {
    Map<?,?> def = mapper.readValue(tpl, Map.class);
    if (def == null) return null; // template 不是合法 JSON 对象（如 "null" 字符串），交给命令模板兜底
    Object comp = def.get("composite");
    if (!(comp instanceof List<?> list)) return null;
    steps = new ArrayList<>();
    for (Object item : list) {
      if (item instanceof Map<?,?> m) {
        Map<String,Object> step = new LinkedHashMap<>();
        step.put("tool", String.valueOf(m.get("tool")));
        Object subArgs = m.get("args");
        step.put("args", subArgs instanceof Map<?,?> am ? new LinkedHashMap<>((Map<?,?>)am) : Map.of());
        steps.add(step);
      }
    }
    if (steps.isEmpty()) return null;
  } catch (Exception e) {
    System.err.println("[composite] 组合工具定义解析失败 " + r.toolName() + ": " + e.getMessage());
    return null;
  }
  StringBuilder sb = new StringBuilder();
  sb.append("==== 组合工具执行: ").append(r.toolName()).append(" ====\n");
  int ok = 0, fail = 0;
  for (Map<String,Object> step : steps) {
    String tool = String.valueOf(step.get("tool"));
    Map<String,Object> subArgs = (Map<String,Object>) step.get("args");
    try {
      // 组合工具的子调用不携带票据：票据绑定的是"某一个工具 + 某一组参数"，
      // 用父工具的票据去执行子工具等于放大授权范围。因此组合工具只能编排只读子工具，
      // 需要变更的动作必须作为独立步骤单独审批。
      ToolCallResponse subRes = execute(new ToolCallRequest(r.runId(), r.nodeId(), tool, subArgs, null, null));
      if (subRes != null && "SUCCESS".equals(subRes.status()) && usableCompositeResult(tool, subRes)) {
        ok++;
        sb.append("✓ ").append(tool).append(":\n").append(subRes.stdout()).append("\n\n");
      } else {
        fail++;
        sb.append("✗ ").append(tool).append(": ").append(subRes != null ? subRes.stderr() : "执行失败").append("\n\n");
      }
    } catch (Exception e) {
      fail++;
      sb.append("✗ ").append(tool).append(": ").append(e.getMessage()).append("\n\n");
    }
  }
  sb.append("==== 完成: 成功 ").append(ok).append(" 项, 失败 ").append(fail).append(" 项 ====");
  String status=fail==0?"SUCCESS":"FAILED";
  return new ToolCallResponse(status,fail==0?0:1,limit(sb.toString()),fail==0?"":"组合工具存在失败或不可用的子工具",System.currentTimeMillis()-start,
    Map.of("tool",r.toolName(),"successCount",ok,"failureCount",fail));
}
private boolean usableCompositeResult(String tool,ToolCallResponse result){
  String out=result.stdout()==null?"":result.stdout().trim();
  if("os.disk.usage".equals(tool)&&out.contains("(no filesystems)")) return false;
  if("os.process.list".equals(tool)&&out.contains("(no processes)")) return false;
  if("os.log.journal_query".equals(tool)&&out.contains("no readable log entries")) return false;
  return true;
}
private List<String> build(String tool,Map<String,Object> args,boolean canWrite,String template){ return switch(tool){
  case "os.service.restart" -> { if(!canWrite) throw new SecurityException("写操作需要有效审批票据"); yield service("restart",args); }
  case "os.nginx.test_config" -> List.of("/usr/bin/sudo","-n","/usr/sbin/nginx","-t");
  case "os.package.list" -> packageCmd();
  default -> { if(template!=null&&!template.isBlank()) yield fromTemplate(template,args); throw new IllegalArgumentException("unregistered tool: "+tool); }}; }
/** 按名称定位文件的可搜索根目录（仅返回路径，不读内容） */
/** 只读查找类工具（find_large_files/locate/file.list/file.info）的宽白名单：
 *  覆盖常见数据/应用目录，解决排查 /data、/var 等分区时被窄白名单误拒的问题；
 *  敏感区（/proc /sys /dev /var/lib/opengauss pg_wal）仍在 safeReadPath/safeLocateRoot 中拦截 */
private static final List<String> READ_ROOTS=List.of("/data","/var","/usr","/opt","/etc","/srv","/root","/home","/tmp");
/** 定位工具专用路径校验：仅允许 READ_ROOTS 前缀 + 动态只读白名单，防止扫描 / 全盘 */
private String safeLocateRoot(String p){
  if(p!=null && p.startsWith("~")) p=System.getProperty("user.home")+p.substring(1);
  if(p==null || p.isBlank()) return null;
  String s=Path.of(p).normalize().toAbsolutePath().toString();
  if(s.contains("..")) return null;
  if(s.equals("/")||s.startsWith("/proc")||s.startsWith("/sys")||s.startsWith("/dev")) return null;
  if(READ_ROOTS.stream().map(this::canonicalPath).noneMatch(root->pathWithin(canonicalPath(s),root)) && !dynamicReadOk(s)) return null;
  if(s.startsWith("/var/lib/opengauss")||s.contains("pg_wal")) return null;
  return s;
}
/**
 * /home 本身只允许列出用户目录名；每个用户 home 仅有 traverse ACL，不能列目录。
 * 因此定位 /home 时显式构造已授权的 Desktop/桌面路径，避免为了找桌面文件而
 * 给 Agent 整个 home 的读取权限。
 */
private List<String> managedHomeLocateRoots(String homeRoot){
  List<String> out=new ArrayList<>();
  Path base=Path.of(homeRoot);
  if(!Files.isDirectory(base)) return out;
  try(DirectoryStream<Path> users=Files.newDirectoryStream(base)){
    for(Path user:users){
      if(!Files.isDirectory(user,LinkOption.NOFOLLOW_LINKS)) continue;
      for(String name:List.of("Desktop","桌面")){
        Path managed=user.resolve(name);
        if(Files.isDirectory(managed,LinkOption.NOFOLLOW_LINKS))
          out.add(managed.toString());
      }
    }
  }catch(IOException ignored){}
  return out;
}
/** os.file.locate 纯 Java 实现：不依赖宿主/rootfs 的 find，兼容 name/pattern/filename/glob，并展开 ~ */
private ToolCallResponse locateJava(ToolCallRequest r, Map<String,Object> a, long start){
  String name=firstNonBlank(a.get("name"),a.get("pattern"),a.get("filename"),a.get("glob"),a.get("keyword"),a.get("query"),a.get("file"),a.get("target")).trim();
  if(name.isBlank()) throw new IllegalArgumentException("name/pattern required");
  String path=String.valueOf(a.getOrDefault("path",String.join(",",READ_ROOTS)));
  String kind=String.valueOf(a.getOrDefault("kind","file")).trim().toLowerCase(Locale.ROOT);
  if(!Set.of("file","directory","any").contains(kind))
    throw new IllegalArgumentException("kind must be file, directory or any");
  boolean includeFiles=!"directory".equals(kind);
  boolean includeDirectories=!"file".equals(kind);
  boolean qemuFilesystem=isQemuView();
  List<String> roots=new ArrayList<>();
  for(String s:expandLocateRootRequests(path)){
    String real=safeLocateRoot(s);
    if(real==null) continue;
    List<String> logicalRoots="/home".equals(real)
        ? managedHomeLocateRoots(real) : List.of(real);
    for(String logical:logicalRoots){
      if(Files.isDirectory(Path.of(logical))) roots.add(logical);
      if(qemuFilesystem && Files.isDirectory(Path.of("/proc/1/root"+logical)))
        roots.add("/proc/1/root"+logical);
    }
  }
  if(roots.isEmpty()) throw new SecurityException("no allowed search path");
  long elapsed=System.currentTimeMillis()-start;
  if(Boolean.TRUE.equals(a.get("dryRun"))){
    return new ToolCallResponse("DRY_RUN",0,"Java locate: name="+name+" path="+String.join(",",roots),"",elapsed,
      Map.of("command",List.of("Files.walk",kind,name,String.join(",",roots)),"dryRun",true));
  }
  PathMatcher matcher;
  try{
    matcher=FileSystems.getDefault().getPathMatcher("glob:"+name);
  }catch(IllegalArgumentException e){
    throw new IllegalArgumentException("bad name glob: "+name);
  }
  // 记录 size + lastModified，让 LLM 能直接判断"大文件 + 久未清理"的病灶，而不只是拿到裸路径
  Map<String,long[]> meta=new TreeMap<>();
  for(String root:roots){
    try{
      Files.walkFileTree(Path.of(root), new SimpleFileVisitor<>(){
        @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs){
          if(includeDirectories && dir.getFileName()!=null && matcher.matches(dir.getFileName())){
            String logical=logicalLocatedPath(dir);
            meta.putIfAbsent(logical, new long[]{0L, attrs.lastModifiedTime().toMillis()});
          }
          return FileVisitResult.CONTINUE;
        }
        @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs){
          if(includeFiles && attrs.isRegularFile() && file.getFileName()!=null && matcher.matches(file.getFileName())){
            String logical=logicalLocatedPath(file);
            meta.putIfAbsent(logical, new long[]{attrs.size(), attrs.lastModifiedTime().toMillis()});
          }
          return FileVisitResult.CONTINUE;
        }
        @Override public FileVisitResult visitFileFailed(Path file, IOException exc){
          return FileVisitResult.CONTINUE;
        }
      });
    }catch(IOException ignored){}
  }
  List<String> lines=new ArrayList<>();
  int count=0;
  for(Map.Entry<String,long[]> e:meta.entrySet()){
    if(count++>=1000) break;
    long size=e.getValue()[0];
    String t=Instant.ofEpochMilli(e.getValue()[1]).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().replace('T',' ');
    lines.add(size+"\t"+t+"\t"+e.getKey());
  }
  String out=lines.isEmpty()?"(no matches)":String.join("\n",lines);
  return new ToolCallResponse("SUCCESS",0,out,"",System.currentTimeMillis()-start,normalize("os.file.locate",out));
}
private List<String> expandLocateRootRequests(String path){
  LinkedHashSet<String> expanded=new LinkedHashSet<>();
  for(String part:String.valueOf(path).split(",")){
    String root=part.trim();
    if(root.isEmpty()) continue;
    // "/" 不是一个可直接扫描的授权根；逐项展开，避免把逗号分隔列表误当成单一路径。
    if("/".equals(root)) expanded.addAll(READ_ROOTS);
    else expanded.add(root);
  }
  return new ArrayList<>(expanded);
}
private String logicalLocatedPath(Path path){
  String logical=path.toString();
  return logical.startsWith("/proc/1/root")
      ? logical.substring("/proc/1/root".length()) : logical;
}
/** 定位可执行程序：纯 Java 按 PATH 搜索，不依赖外部 which */
private ToolCallResponse whichJava(Map<String,Object> a,long start){
  String cmd=String.valueOf(a.getOrDefault("cmd",a.getOrDefault("name",""))).trim();
  if(cmd.isBlank()) throw new IllegalArgumentException("cmd required");
  if(!cmd.matches("[A-Za-z0-9._-]+")) throw new SecurityException("bad cmd name");
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.bin.which","Java which: cmd="+cmd,start);
  String pathEnv=System.getenv("PATH");
  if(pathEnv==null||pathEnv.isBlank()) pathEnv="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
  for(String dir:pathEnv.split(java.io.File.pathSeparator)){
    if(dir.isBlank()) continue;
    Path p=realPath(dir).resolve(cmd);
    if(Files.isRegularFile(p)&&(Files.isExecutable(p)||System.getProperty("os.name","").toLowerCase(Locale.ROOT).contains("win"))) return javaOk("os.bin.which",p.toString(),start);
  }
  // QEMU 模拟 loongarch64 环境兜底：guest 软件装在 rootfs，PATH 之外的常见目录也查一遍
  if(Files.exists(Path.of("/opt/loongarch-rootfs"))){
    for(String dir:List.of("/opt/loongarch-rootfs/usr/sbin","/opt/loongarch-rootfs/usr/bin","/opt/loongarch-rootfs/sbin","/opt/loongarch-rootfs/bin")){
      Path p=realPath(dir).resolve(cmd);
      if(Files.isRegularFile(p)&&Files.isExecutable(p)) return javaOk("os.bin.which",p.toString()+"（QEMU rootfs 内）",start);
    }
  }
  throw new IllegalArgumentException("not found: "+cmd);
}
private ToolCallResponse envJava(Map<String,Object> a,long start){
  String name=String.valueOf(a.getOrDefault("name","")).trim();
  if(name.isBlank()) throw new IllegalArgumentException("name required");
  if(!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new SecurityException("bad env name");
  // 执行器进程持有签名密钥，只允许查询非敏感的运行环境信息。
  if(!Set.of("PATH","HOME","USER","SHELL","LANG","TZ","JAVA_HOME","HOSTNAME","TMPDIR","PWD","LC_ALL").contains(name))
    return new ToolCallResponse("BLOCKED",1,"","该环境变量不在可查询列表中",System.currentTimeMillis()-start,Map.of());
  String v=System.getenv(name);
  return javaOk("os.env.get",name+"="+(v==null?"(not set)":v),start);
}
private ToolCallResponse memoryJava(long start){
  long total=totalMemBytes();
  long free=0;
  try{
    for(String line:Files.readAllLines(Path.of("/proc/meminfo"),StandardCharsets.UTF_8)){
      if(line.startsWith("MemFree:")){
        String[] p=line.trim().split("\\s+");
        if(p.length>1) free=Long.parseLong(p[1])*1024L;
        break;
      }
    }
  }catch(Exception ignored){}
  long used=Math.max(0,total-free);
  return javaOk("os.sys.memory",String.format("total=%s used=%s free=%s",humanBytes(total),humanBytes(used),humanBytes(free)),start);
}
private ToolCallResponse diskUsageJava(long start){
  List<String> out=new ArrayList<>();
  Set<String> seen=new HashSet<>();
  try{
    for(String line:Files.readAllLines(Path.of("/proc/mounts"),StandardCharsets.UTF_8)){
      String[] f=line.split("\\s+");
      if(f.length<2) continue;
      String mp=f[1].replace("\\040"," ");
      if(!mp.startsWith("/")) continue;
      Path p=mp.equals("/")?(isQemuView()?Path.of("/proc/1/root"):Path.of("/")):realPath(mp);
      if(!Files.exists(p)) continue;
      FileStore fs;
      try{ fs=Files.getFileStore(p); }catch(Exception e){ continue; }
      if(!seen.add(fs.name())) continue;
      try{
        long total=fs.getTotalSpace(), usable=fs.getUsableSpace();
        long used=total-usable;
        int pct=total>0?(int)(used*100/total):0;
        out.add(String.format("%-24s %10s %10s %10s %3d%% %s",fs.name(),humanBytes(total),humanBytes(used),humanBytes(usable),pct,mp));
      }catch(Exception ignored){}
      if(out.size()>=20) break;
    }
  }catch(Exception ignored){}
  if(out.isEmpty()){
    try{
      FileStore fs=Files.getFileStore(isQemuView()?Path.of("/proc/1/root"):Path.of("/"));
      long total=fs.getTotalSpace(), usable=fs.getUsableSpace();
      long used=total-usable;
      out.add(String.format("%-24s %10s %10s %10s %3d%% /",fs.name(),humanBytes(total),humanBytes(used),humanBytes(usable),total>0?(int)(used*100/total):0));
    }catch(Exception ignored){}
  }
  return javaOk("os.disk.usage",out.isEmpty()?"(no filesystems)":String.join("\n",out),start);
}
private List<String> packageCmd(){
  if(Files.exists(Path.of("/usr/bin/rpm"))) return List.of("/usr/bin/rpm","-qa","--last");
  if(Files.exists(Path.of("/usr/bin/dpkg"))) return List.of("/usr/bin/dpkg","-l");
  return List.of("/bin/cat","/etc/os-release");
}
/** 可读/可修改的配置文件白名单：nginx/ssh/redis/security/opengauss 配置目录 + 系统级配置 + 本代理配置 + Maven 全局 settings.xml + 动态白名单 */
private boolean isMavenGlobalSettings(String s){
  if(!s.endsWith("/conf/settings.xml")) return false;
  String install=s.substring(0,s.length()-"/conf/settings.xml".length());
  String dir=install.substring(install.lastIndexOf('/')+1);
  if(!dir.matches("(?i)(apache-)?maven[-._0-9a-zA-Z]*")) return false;
  return s.startsWith("/usr/local/") || s.startsWith("/opt/") || s.startsWith("/usr/share/")
      || s.startsWith("/opt/loongarch-rootfs/usr/local/") || s.startsWith("/opt/loongarch-rootfs/opt/") || s.startsWith("/opt/loongarch-rootfs/usr/share/");
}
private boolean isMavenUserSettings(String s){
  return s.matches("/(root|home/[^/]+)/\\.m2/settings\\.xml")
      || s.matches("/opt/loongarch-rootfs/(root|home/[^/]+)/\\.m2/settings\\.xml");
}
private String safeConfigPath(String p,boolean write){
  String s=logicalPath(p);
  if(s.isBlank()) throw new IllegalArgumentException("path required: 必须传配置文件绝对路径，如 /usr/local/maven3.8/conf/settings.xml 或 /root/.m2/settings.xml");
  if(s.equals("/")||s.contains("..")||s.contains("/var/lib/opengauss")||s.contains("pg_wal")
      ||(!write&&sensitivePath(s))) throw new SecurityException("path not allowed: "+p);
  boolean ok = pathWithin(s,"/etc/nginx") || pathWithin(s,"/etc/ssh") || pathWithin(s,"/etc/redis")
    || pathWithin(s,"/etc/security") || pathWithin(s,"/etc/opengauss") || pathWithin(s,"/opt/os-agent")
    || s.equals("/etc/sysctl.conf") || s.equals("/etc/profile") || s.equals("/etc/bashrc") || s.equals("/etc/environment")
    || isMavenGlobalSettings(s)
    || isMavenUserSettings(s)
    || s.equals(Path.of(System.getProperty("user.home"), ".m2", "settings.xml").normalize().toAbsolutePath().toString())
    // 动态白名单：读场景需 read 权限，写场景需 write 权限
    || (write ? dynamicWriteOk(s) : dynamicReadOk(s));
  if(!ok) throw new SecurityException("path not allowed: "+p+PATH_HINT);
  return s;
}
private String safeGenericPath(String p,boolean write){
  String s=logicalPath(p);
  if(s.isBlank()) throw new IllegalArgumentException("path required");
  if(s.equals("/")||s.contains("..")||s.contains("/var/lib/opengauss")||s.contains("pg_wal")) throw new SecurityException("path not allowed: "+p);
  boolean ok=ALLOWED_ROOTS.stream().map(this::canonicalPath).anyMatch(root->pathWithin(canonicalPath(s),root))
      || (write && isDesktopPath(s))
      || (write?dynamicWriteOk(s):dynamicReadOk(s));
  if(!ok) throw new SecurityException("path not allowed: "+p+PATH_HINT);
  return s;
}
/** 桌面路径（root 桌面 /root/Desktop、普通用户 /home/<用户>/Desktop）：属于用户个人文件区。
 *  写操作（如删除桌面文件）可经审批放行，而不是直接拒绝；/root 下其它敏感目录（.ssh 等）仍不放行。
 *  兼容麒麟/统信等中文本地化系统：桌面目录可能是 /home/<用户>/桌面、/root/桌面（不依赖 xdg-user-dir，直接按目录名匹配） */
private boolean isDesktopPath(String s){
  return pathWithin(s,"/root/Desktop") || pathWithin(s,"/root/桌面")
      || s.matches("/home/[^/]+/(Desktop|桌面)(/.*)?");
}
/** 只读查找类工具（find_large_files/file.list/file.info）路径校验：使用更宽的 READ_ROOTS，
 *  同时仍拦截根目录、/proc /sys /dev 及 opengauss 敏感区，防止扫描全盘或触碰数据目录 */
private String safeReadPath(String p){
  String s=logicalPath(p);
  if(s.isBlank()) throw new IllegalArgumentException("path required");
  if(s.equals("/")||s.contains("..")||s.contains("/var/lib/opengauss")||s.contains("pg_wal")||sensitivePath(s)
     ||pathWithin(s,"/proc")||pathWithin(s,"/sys")||pathWithin(s,"/dev"))
    throw new SecurityException("path not allowed: "+p);
  boolean ok=READ_ROOTS.stream().map(this::canonicalPath).anyMatch(root->pathWithin(canonicalPath(s),root))||dynamicReadOk(s);
  if(!ok) throw new SecurityException("path not allowed: "+p+PATH_HINT);
  return s;
}
private boolean isQemuView(){
  return qemuView;
}
/** 允许管理的单元集合（已归一化为带后缀的全名） */
private Set<String> allowedUnits(){
  Set<String> out=new LinkedHashSet<>();
  for(String s:String.valueOf(allowedUnitsRaw==null?"":allowedUnitsRaw).split("[,;\\s]+")){
    String t=s.trim();
    if(!t.isEmpty()) out.add(unitName(t));
  }
  return out;
}
/** 单元名归一化：systemctl 认为 "nginx" 与 "nginx.service" 等价，但 sudoers/polkit 是逐字匹配，
 *  因此对外发出的命令一律使用带后缀的全名。 */
private String unitName(String raw){
  String s=raw==null?"":raw.trim();
  if(s.isEmpty()) throw new IllegalArgumentException("serviceName required");
  if(!s.matches("[A-Za-z0-9@_.:\\-]+")) throw new SecurityException("bad unit name: "+raw);
  return s.contains(".")?s:s+".service";
}
/** 单元短名（去掉 .service），供纯 Java 的状态探测复用 */
private String unitBase(String unit){
  return unit.endsWith(".service")?unit.substring(0,unit.length()-".service".length()):unit;
}
/** 校验单元在允许集合内，并返回归一化全名 */
private String allowedUnit(String raw){
  String unit=unitName(raw);
  if(!allowedUnits().contains(unit))
    throw new SecurityException("service not allowed: "+unit
      +"（允许集合由 EXECUTOR_ALLOWED_UNITS/ALLOW_UNITS 声明，且必须与 sudoers 白名单一致，当前允许："+String.join(" ",allowedUnits())+"）");
  return unit;
}
/** 特权动作统一出口。
 *  · 配置了 actiond：本进程零特权，动作交给以 agent_ops 运行的 actiond（它独立校验审批票据后执行）；
 *  · 未配置：退回本进程 sudo 白名单直调。两条路径的允许集合完全一致。 */
private ToolCallResponse privileged(String action,Map<String,Object> params,List<String> sudoFallback,String tool,Map<String,Object> toolArgs,String token,long start){
  if(actiondUrl!=null&&!actiondUrl.isBlank()) return actiondCall(action,params,tool,toolArgs,token,start);
  return runProcess(sudoFallback,tool,start);
}
/** 调用特权动作代理 actiond：只传结构化动作名与受约束参数，从不传命令行字符串 */
private ToolCallResponse actiondCall(String action,Map<String,Object> params,String tool,Map<String,Object> toolArgs,String token,long start){
  try{
    Map<String,Object> req=new LinkedHashMap<>();
    req.put("action",action);
    req.put("params",params==null?Map.of():params);
    req.put("executionToken",token==null?"":token);
    req.put("toolName",tool);
    req.put("toolArgs",toolArgs==null?Map.of():toolArgs);
    String payload=mapper.writeValueAsString(req);
    java.net.HttpURLConnection conn=(java.net.HttpURLConnection) java.net.URI.create(actiondUrl.replaceAll("/+$","")+"/action").toURL().openConnection();
    conn.setRequestMethod("POST");
    conn.setConnectTimeout(5000);
    conn.setReadTimeout(120000);
    conn.setDoOutput(true);
    conn.setRequestProperty("Content-Type","application/json");
    try(java.io.OutputStream os=conn.getOutputStream()){ os.write(payload.getBytes(StandardCharsets.UTF_8)); }
    int code=conn.getResponseCode();
    java.io.InputStream is=code<400?conn.getInputStream():conn.getErrorStream();
    String body=is==null?"":new String(is.readAllBytes(),StandardCharsets.UTF_8);
    @SuppressWarnings("unchecked")
    Map<String,Object> res=mapper.readValue(body,Map.class);
    String status=String.valueOf(res.getOrDefault("status",code==200?"SUCCESS":"FAILED"));
    String out=String.valueOf(res.getOrDefault("stdout",""));
    String err=String.valueOf(res.getOrDefault("stderr",""));
    int exit=((Number)res.getOrDefault("exitCode",code==200?0:1)).intValue();
    return new ToolCallResponse(status,exit,limit(out),limit(err),System.currentTimeMillis()-start,normalize(tool,out.isEmpty()?err:out));
  }catch(Exception e){
    return new ToolCallResponse("FAILED",1,"","特权动作代理不可用（"+actiondUrl+"）："+e.getMessage(),System.currentTimeMillis()-start,Map.of("action",action));
  }
}
/** 轮转日志判定：仅 messages-20260806 / syslog.1 / *.gz 这类"已归档"日志可被清理，
 *  活跃日志与数据库日志一律不算（OS 侧 helper 会再校验一次，双层判定）。 */
static boolean isArchivedLogPath(String p){
  if(p==null) return false;
  String s=p.trim();
  if(!s.startsWith("/var/log/")) return false;
  if(s.contains("..")) return false;
  String name=s.substring(s.lastIndexOf('/')+1);
  if(!name.matches("[A-Za-z0-9._-]+")) return false;
  String low=name.toLowerCase(Locale.ROOT);
  for(String db:List.of("mysql","mariadb","opengauss","postgres","pg_","redis","mongod","oracle"))
    if(low.contains(db)) return false;
  return name.matches(".*-\\d{8}(\\.(gz|xz|zst|bz2))?$")||name.matches(".*\\.\\d+(\\.(gz|xz|zst|bz2))?$")||name.matches(".*\\.(gz|xz|zst|bz2)$");
}
private String logicalPath(String p){
  if(p!=null&&p.startsWith("~")) p=System.getProperty("user.home")+p.substring(1);
  if(p==null||p.isBlank()) return "";
  String s=Path.of(p).normalize().toAbsolutePath().toString();
  if(s.startsWith("/proc/1/root")) s=s.substring("/proc/1/root".length());
  if(s.isEmpty()) s="/";
  return s;
}
private Path realPath(String logical){
  return isQemuView()?Path.of("/proc/1/root"+logical):Path.of(logical);
}
private List<Path> viewPaths(String logical){
  if(!isQemuView()) return List.of(Path.of(logical));
  return List.of(Path.of(logical), Path.of("/proc/1/root"+logical));
}
private Path firstExisting(String logical){
  for(Path p:viewPaths(logical)) if(Files.exists(p)) return p;
  return viewPaths(logical).get(0);
}
private String viewNameList(String logical){
  List<String> names=new ArrayList<>();
  for(Path p:viewPaths(logical)) names.add(p.toString());
  return String.join(", ", names);
}
private Path procRoot(){
  return isQemuView()?Path.of("/proc/1/root/proc"):Path.of("/proc");
}
private ToolCallResponse javaOk(String tool,String out,long start){
  return new ToolCallResponse("SUCCESS",0,limit(out),"",System.currentTimeMillis()-start,normalize(tool,out));
}
private ToolCallResponse javaDry(String tool,String desc,long start){
  return new ToolCallResponse("DRY_RUN",0,desc,"",System.currentTimeMillis()-start,Map.of("command",desc,"dryRun",true));
}
private ToolCallResponse dryBlockedResponse(String tool,long start){
  String msg="写操作需要有效、未过期、且绑定当前任务与本次参数的一次性审批票据"
    +(lastTokenReject.get()==null?"":"（票据判定："+lastTokenReject.get()+"）");
  return new ToolCallResponse("BLOCKED",77,"",msg,System.currentTimeMillis()-start,
    Map.of("approvalRequired",true,"tokenRejectReason",String.valueOf(lastTokenReject.get())));
}
/** 本次请求的票据判定原因，仅用于把"为什么没放行"如实回给审计与前端 */
private final ThreadLocal<String> lastTokenReject=new ThreadLocal<>();
/** 读取配置文件内容（仅白名单配置路径，纯 Java，支持 QEMU /proc/1/root 双视图） */
private ToolCallResponse readJava(Map<String,Object> a,long start){
  String path=safeConfigPath(String.valueOf(a.getOrDefault("path","")),false);
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.read","Java read: path="+path,start);
  Path p=firstExisting(path);
  if(!Files.exists(p)) throw new IllegalArgumentException("file not found: "+path+" (checked "+viewNameList(path)+")");
  if(Files.isDirectory(p)) throw new IllegalArgumentException("path is directory: "+path);
  String out;
  try{ out=Files.readString(p,StandardCharsets.UTF_8); }catch(IOException e){ throw new IllegalArgumentException("read failed: "+e); }
  return javaOk("os.file.read",out,start);
}
private ToolCallResponse infoJava(Map<String,Object> a,long start){
  String path=safeReadPath(String.valueOf(a.getOrDefault("path","")));
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.info","Java stat: path="+path,start);
  Path p=realPath(path);
  if(!Files.exists(p)) throw new IllegalArgumentException("file not found: "+path);
  BasicFileAttributes attrs;
  try{ attrs=Files.readAttributes(p,BasicFileAttributes.class); }catch(IOException e){ throw new IllegalArgumentException("stat failed: "+e); }
  String out=String.format("path=%s%nsize=%d%nisDirectory=%s%nisRegularFile=%s%nlastModified=%s",path,attrs.size(),attrs.isDirectory(),attrs.isRegularFile(),attrs.lastModifiedTime());
  return javaOk("os.file.info",out,start);
}
private ToolCallResponse listJava(Map<String,Object> a,long start){
  String path=safeReadPath(String.valueOf(a.getOrDefault("path","/opt/os-agent")));
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.list","Java ls: path="+path,start);
  Path p=realPath(path);
  if(!Files.isDirectory(p)) throw new IllegalArgumentException("not a directory: "+path);
  List<String> items=new ArrayList<>();
  try(var ds=Files.newDirectoryStream(p)){
    for(Path f:ds){
      String name=f.getFileName()==null?f.toString():f.getFileName().toString();
      boolean isDir=Files.isDirectory(f);
      long size=0; long mtime=0;
      try{
        BasicFileAttributes fa=Files.readAttributes(f,BasicFileAttributes.class);
        size=fa.size();
        mtime=fa.lastModifiedTime().toMillis();
      }catch(IOException ignored){}
      String t=Instant.ofEpochMilli(mtime).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString().replace('T',' ');
      // 文件显示字节大小；目录显示 "-"（递归大小用 os.file.du 查询，避免 list 全量递归过慢）
      String sizeStr=isDir?"-":String.valueOf(size);
      items.add(sizeStr+"\t"+t+"\t"+name+(isDir?"/":""));
    }
  }catch(IOException e){ throw new IllegalArgumentException("list failed: "+e); }
  items.sort(Comparator.naturalOrder());
  String out=items.isEmpty()?"(empty)":String.join("\n",items);
  return javaOk("os.file.list",out,start);
}
/** 目录/文件占用空间统计（du 等价）：递归累加所有文件字节数，返回人类可读大小 + 顶层条目明细 */
private ToolCallResponse duJava(Map<String,Object> a,long start){
  String path=safeReadPath(String.valueOf(a.getOrDefault("path","/opt/os-agent")));
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.du","Java du: path="+path,start);
  Path p=realPath(path);
  if(!Files.exists(p)) throw new IllegalArgumentException("not found: "+path);
  StringBuilder sb=new StringBuilder();
  long total=duRecurse(p,sb,0);
  sb.insert(0,"==== 大小统计: "+path+" ====\n");
  sb.append("\n==== 合计: ").append(humanSize(total)).append(" (").append(total).append(" 字节) ====");
  return javaOk("os.file.du",sb.toString(),start);
}
private long duRecurse(Path p,StringBuilder sb,int depth){
  if(Files.isSymbolicLink(p)) return 0;
  long total=0;
  try{
    if(Files.isDirectory(p)){
      // 目录：先统计直属子项（便于 LLM 定位"谁占空间大"），再递归
      List<Path> children=new ArrayList<>();
      try(var ds=Files.newDirectoryStream(p)){ for(Path c:ds) children.add(c); }
      children.sort(Comparator.comparing(Path::toString));
      for(Path c:children){
        long sz=duRecurse(c,sb,depth+1);
        total+=sz;
      }
      sb.append("  ".repeat(Math.min(depth,8))).append(humanSize(total)).append("\t").append(stripRoot(p)).append("/\n");
    }else{
      try{ total=Files.size(p); }catch(IOException ignored){}
    }
  }catch(IOException ignored){}
  return total;
}
private String stripRoot(Path p){
  String s=p.toString();
  if(s.startsWith("/proc/1/root")) s=s.substring("/proc/1/root".length());
  return s.isEmpty()?"/":s;
}
private String humanSize(long b){
  if(b<1024) return b+"B";
  double v=b; String[] u={"B","K","M","G","T"}; int i=0;
  while(v>=1024&&i<u.length-1){ v/=1024; i++; }
  return String.format(i==0?"%.0f%s":"%.1f%s",v,u[i]);
}
/** 纯 Java 增量比对：当前文件 vs 拟写入内容，不依赖外部 diff */
private ToolCallResponse diffJava(String tool,Map<String,Object> a,long start){
  String path=safeConfigPath(String.valueOf(a.getOrDefault("path","")),false);
  String content=String.valueOf(a.getOrDefault("content",""));
  if(content.isBlank()) throw new IllegalArgumentException("content required");
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry(tool,"Java diff: path="+path,start);
  Path p=firstExisting(path);
  List<String> cur=new ArrayList<>();
  if(Files.exists(p)){
    try{ cur=new ArrayList<>(Files.readAllLines(p,StandardCharsets.UTF_8)); }catch(IOException e){ throw new IllegalArgumentException("read failed: "+e); }
  }
  List<String> next=List.of(content.split("\n",-1));
  return javaOk(tool,renderDiff(path,cur,next),start);
}
private String renderDiff(String path,List<String> cur,List<String> next){
  if(cur.equals(next)) return "==== 无差异: "+path+" ====";
  List<String> lines=diffLines(cur,next);
  int changed=0;
  for(String s:lines) if(s.startsWith("+")||s.startsWith("-")) changed++;
  StringBuilder sb=new StringBuilder();
  sb.append("--- ").append(path).append("(当前)\n");
  sb.append("+++ ").append(path).append("(拟修改)\n");
  sb.append("@@ 差异行数: ").append(changed).append(" @@\n");
  for(String s:lines) sb.append(s).append('\n');
  return sb.toString();
}
private List<String> diffLines(List<String> a,List<String> b){
  int n=a.size(),m=b.size();
  int[][] dp=new int[n+1][m+1];
  for(int i=n-1;i>=0;i--){
    for(int j=m-1;j>=0;j--){
      dp[i][j]=a.get(i).equals(b.get(j))?dp[i+1][j+1]+1:Math.max(dp[i+1][j],dp[i][j+1]);
    }
  }
  List<String> out=new ArrayList<>();
  int i=0,j=0;
  while(i<n&&j<m){
    if(a.get(i).equals(b.get(j))){ out.add(" "+a.get(i)); i++; j++; }
    else if(dp[i+1][j]>=dp[i][j+1]){ out.add("-"+a.get(i)); i++; }
    else{ out.add("+"+b.get(j)); j++; }
  }
  while(i<n){ out.add("-"+a.get(i)); i++; }
  while(j<m){ out.add("+"+b.get(j)); j++; }
  return out;
}
/** 应用修改：默认整体覆盖；mode=insert 时在指定锚点前/后插入片段。纯 Java 实现，避免 QEMU 下嵌套 exec 127 */
private ToolCallResponse applyJava(Map<String,Object> a,boolean canWrite,long start){
  String path=safeConfigPath(String.valueOf(a.getOrDefault("path","")),true);
  String content=String.valueOf(a.getOrDefault("content",""));
  if(content.isBlank()) throw new IllegalArgumentException("content required");
  String mode=String.valueOf(a.getOrDefault("mode","overlay")).trim();
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.config.apply","Java apply: path="+path+" mode="+mode,start);
  if(!canWrite) return dryBlockedResponse("os.config.apply",start);
  Path target=firstExisting(path);
  if(contentContainsPlaceholder(content)) throw new IllegalArgumentException("apply refused: content looks like a placeholder, not real config: "+firstLineOf(content));
  if(!"insert".equalsIgnoreCase(mode) && path.endsWith(".xml") && !isWellFormedXml(content)) throw new IllegalArgumentException("apply refused: invalid XML content for "+path);
  if("insert".equalsIgnoreCase(mode)){
    String anchor=String.valueOf(a.getOrDefault("anchor","")).trim();
    if(anchor.isBlank()) throw new IllegalArgumentException("anchor required for mode=insert（如 </mirrors>）");
    String pos=String.valueOf(a.getOrDefault("position","before")).trim();
    if(!pos.equals("before")&&!pos.equals("after")) pos="before";
    if(!Files.exists(target)) throw new IllegalArgumentException("file not found: "+path);
    String cur;
    try{ cur=Files.readString(target,StandardCharsets.UTF_8); }catch(IOException e){ throw new IllegalArgumentException("insert failed: "+e); }
    if(cur.contains(content)){
      String msg="==== 内容已存在，跳过插入: "+path+" ====";
      return javaOk("os.config.apply",msg,start);
    }
    int idx=cur.indexOf(anchor);
    if(idx<0) throw new IllegalArgumentException("anchor not found: "+anchor);
    Path bak=target.resolveSibling(target.getFileName().toString()+".osagent.bak."+System.currentTimeMillis());
    String ins=content.endsWith("\n")?content:content+"\n";
    String updated;
    if("after".equals(pos)){
      String pre=ins.startsWith("\n")?ins:"\n"+ins;
      int at=idx+anchor.length();
      updated=cur.substring(0,at)+pre+cur.substring(at);
    }else{
      updated=cur.substring(0,idx)+ins+cur.substring(idx);
    }
    try{
      Files.writeString(bak,cur,StandardCharsets.UTF_8);
      Files.writeString(target,updated,StandardCharsets.UTF_8);
    }catch(IOException e){ throw new IllegalArgumentException("insert failed: "+e); }
    String msg="==== 已插入: "+path+" (position="+pos+", 锚点="+anchor+") ==== 备份: "+bak+" ====";
    return javaOk("os.config.apply",msg,start);
  }
  Path bak=target.resolveSibling(target.getFileName().toString()+".osagent.bak."+System.currentTimeMillis());
  try{
    if(Files.exists(target)&&Files.isRegularFile(target)){
      Files.copy(target,bak,StandardCopyOption.REPLACE_EXISTING);
    }
    Files.writeString(target,content,StandardCharsets.UTF_8);
  }catch(IOException e){ throw new IllegalArgumentException("apply failed: "+e); }
  String msg="==== 已写入: "+path+" ====\n==== 备份: "+bak+" ====";
  return javaOk("os.config.apply",msg,start);
}
private boolean contentContainsPlaceholder(String s){
  if(s==null) return false;
  return s.contains("${") || s.contains("根据s1结果") || s.contains("根据s2结果")
      || s.contains("此处仅计划") || s.contains("此处先进行dryRun预演")
      || s.contains("新的配置内容") || s.contains("实际修改内容")
      || s.contains("占位") || s.contains("占位符") || s.contains("待生成");
}
private String firstLineOf(String s){
  if(s==null||s.isBlank()) return "";
  return s.lines().filter(x->!x.isBlank()).findFirst().orElse("").trim();
}
private boolean isWellFormedXml(String content){
  try{
    DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();
    f.setNamespaceAware(true);
    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
    f.setFeature("http://xml.org/sax/features/external-general-entities",false);
    f.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
    f.setXIncludeAware(false);
    f.setExpandEntityReferences(false);
    DocumentBuilder b=f.newDocumentBuilder();
    b.parse(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
    return true;
  }catch(Exception e){ return false; }
}
/** 精确替换配置片段：只改目标文本，保留文件其余内容；XML 文件写前校验合法性 */
private ToolCallResponse replaceJava(Map<String,Object> a,boolean canWrite,long start){
  String path=safeConfigPath(String.valueOf(a.getOrDefault("path","")),true);
  // diff 模式：SEARCH/REPLACE 多块（参考 replace_in_file 方案），与 oldText/newText 二选一
  String diff=String.valueOf(a.getOrDefault("diff",""));
  if(!diff.isBlank()){
    if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.config.replace","Java replace(diff): path="+path,start);
    if(!canWrite) return dryBlockedResponse("os.config.replace",start);
    return replaceDiffJava(path,diff,a,start);
  }
  String oldText=String.valueOf(a.getOrDefault("oldText",""));
  // newText 可为空字符串（表示精准删除该片段）；仅当未显式传 newText 参数时才报错
  if(!a.containsKey("newText")) throw new IllegalArgumentException("newText required");
  String newText=String.valueOf(a.get("newText"));
  if(oldText.isBlank()) throw new IllegalArgumentException("oldText required");
  // 占位符/推测文本防护：LLM 曾把描述性文字当 oldText 传入（如"需要根据s1结果确定""待定..."），必然匹配失败；直接拦截并给出正确指引
  String oldLower=oldText.toLowerCase(Locale.ROOT);
  if(oldText.contains("占位符")||oldText.contains("placeholder")||oldText.contains("需要根据")
      ||oldText.contains("先用")||oldText.contains("待补充")||oldText.contains("此处用")
      ||oldText.contains("待定")||oldText.contains("待确认")||oldText.contains("稍后")
      ||oldText.contains("尚未确定")||oldText.contains("未确定")||oldText.contains("后续填写")
      ||oldText.contains("${")||oldText.contains("xxx")||oldText.contains("xxx路径")
      ||oldText.contains("...")||oldText.contains(">...<")||oldText.contains("\n...")
      ||oldLower.contains("todo")||oldLower.contains("tbd")||oldLower.contains("tobe determined")
      ||oldLower.contains("to be determined")||oldLower.contains("to be confirmed")||oldLower.contains("later")){
    throw new IllegalArgumentException("oldText 疑似占位符/推测文本/省略写法（含 ...），已拒绝执行："+oldText+"。请先用 os.file.read 读取文件，从实际输出中逐字复制要替换的内容作为 oldText（含缩进/换行），严禁省略写法（如 <mirror>...</mirror>、\"实际读取到的...\" 等描述性文字）；也可改用 diff 模式（SEARCH/REPLACE，容忍缩进差异）再调用 os.config.replace");
  }
  int occurrence=Math.max(1,toInt(a.getOrDefault("occurrence","1"),1,1000));
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.config.replace","Java replace: path="+path+" oldText="+oldText+" newText="+newText,start);
  if(!canWrite) return dryBlockedResponse("os.config.replace",start);
  Path target=firstExisting(path);
  String cur;
  try{ cur=Files.readString(target,StandardCharsets.UTF_8); }catch(IOException e){ throw new IllegalArgumentException("read failed: "+e); }
  int idx=-1, found=0, from=0;
  while(true){
    int i=cur.indexOf(oldText,from);
    if(i<0) break;
    found++;
    if(found==occurrence){ idx=i; break; }
    from=i+oldText.length();
  }
  int matchLen=oldText.length();
  String matchMode="精确";
  // 精确匹配失败时降级为宽松匹配（忽略每行首尾空白），与 diff/SEARCH-REPLACE 模式同策略：容忍缩进差异，避免 oldText 与文件空白数不一致导致误报 not found
  if(idx<0 && found==0){
    int[] r=findRelaxedMatchWithLen(cur,oldText);
    if(r!=null){ idx=r[0]; matchLen=r[1]; matchMode="宽松(忽略行首尾空白)"; }
  }
  // 第3级：值级自动纠偏——oldText 是裸值（如 URL，不含 XML 标签）时，在文件中找含相似值的行（如 <url>xxx</url>），
  // 只替换值部分、保留标签结构，相似度阈值 0.85（仅处理高度相似如域名记错 mirrors vs repo），防止误改
  if(idx<0 && found==0 && !oldText.contains("<") && !oldText.contains(">")){
    int[] r=findSimilarValueMatch(cur,oldText);
    if(r!=null){
      String orig=oldText;
      idx=r[0]; matchLen=r[1];
      oldText=cur.substring(idx, idx+matchLen);
      matchMode="自动纠偏(值相似度"+String.format("%.0f%%",charSimilarity(oldText,orig)*100)+")";
    }
  }
  if(idx<0){
    if(found==0) throw new IllegalArgumentException("oldText not found: "+oldText+"。\n"+snippetAround(cur,oldText)+"请从上方 os.file.read 输出片段中逐字复制要替换的原文作为 oldText（含缩进/换行，严禁占位符/推测文本）；若目标内容不存在于该文件，可能配置在用户级 ~/.m2/settings.xml 等另一个文件中");
    throw new IllegalArgumentException("only "+found+" occurrence(s) found, occurrence="+occurrence+" out of range");
  }
  String updated=cur.substring(0,idx)+newText+cur.substring(idx+matchLen);
  String validationErr=validationError(path,updated);
  if(validationErr!=null) throw new IllegalArgumentException("replace refused: "+validationErr+" for "+path);
  Path bak=target.resolveSibling(target.getFileName().toString()+".osagent.bak."+System.currentTimeMillis());
  try{
    Files.writeString(bak,cur,StandardCharsets.UTF_8);
    Files.writeString(target,updated,StandardCharsets.UTF_8);
  }catch(IOException e){ throw new IllegalArgumentException("replace failed: "+e); }
  String msg="==== 已替换: "+path+" (occurrence="+occurrence+", "+matchMode+"匹配) ====\n==== 备份: "+bak+" ====\nold: "+oldText+"\nnew: "+newText;
  return javaOk("os.config.replace",msg,start);
}
/** diff 模式（replace_in_file 方案）：解析 SEARCH/REPLACE 多块并依次应用；每块先精确匹配，失败后宽松匹配（忽略行首尾空白）；全部应用后做合法性校验与备份 */
private ToolCallResponse replaceDiffJava(String path,String rawDiff,Map<String,Object> a,long start){
  String cleaned=stripCodeFence(rawDiff);
  List<String[]> blocks=parseReplaceDiff(cleaned);
  if(blocks.isEmpty()) throw new IllegalArgumentException("diff 格式错误：未解析到任何 SEARCH/REPLACE 块，请使用 ------- SEARCH <原文> ======= <新内容> +++++++ REPLACE 格式");
  Path target=firstExisting(path);
  String cur;
  try{ cur=Files.readString(target,StandardCharsets.UTF_8); }catch(IOException e){ throw new IllegalArgumentException("read failed: "+e); }
  StringBuilder log=new StringBuilder();
  String updated=cur;
  for(int i=0;i<blocks.size();i++){
    String search=blocks.get(i)[0];
    String replace=blocks.get(i)[1];
    if(search==null||search.isBlank()) throw new IllegalArgumentException("format_error: 第"+(i+1)+"个 SEARCH 块为空，必须包含要替换的原文");
    String lower=search.toLowerCase(Locale.ROOT);
    if(search.contains("占位符")||search.contains("placeholder")||search.contains("需要根据")||search.contains("先用")
        ||search.contains("待补充")||search.contains("待定")||search.contains("待确认")||search.contains("稍后")
        ||search.contains("尚未确定")||search.contains("${")||search.contains("...")||search.contains(">...<")
        ||lower.contains("todo")||lower.contains("tbd")||lower.contains("to be determined")){
      throw new IllegalArgumentException("第"+(i+1)+"个 SEARCH 块疑似占位符/推测文本，已拒绝执行。请先用 os.file.read 读取文件，从实际输出中复制真实内容作为 SEARCH 块");
    }
    int idx=updated.indexOf(search);
    int searchLen=search.length();
    String mode="精确";
    if(idx<0){
      int[] r=findRelaxedMatchWithLen(updated,search);
      if(r!=null){ idx=r[0]; searchLen=r[1]; mode="宽松(忽略空白)"; }
    }
    if(idx<0){
      throw new IllegalArgumentException("第"+(i+1)+"个 SEARCH 块未找到 (search_not_found)。\n"+snippetAround(updated,search)+"SEARCH 首行: "+search.split("\n",-1)[0].trim()+"\n请先用 os.file.read 读取最新文件内容，确认 SEARCH 块为完整行且含正确缩进/换行（注意文件换行符可能是 CRLF，与 LF 在逐字节匹配时不等价）；多个块须按在文件中出现的顺序排列。若整块匹配困难，改用唯一单行替换：SEARCH/REPLACE 各只含一行，该行必须为文件中唯一出现的完整行（如 <url>https://.../</url>、<id>xxx</id>），逐行分别替换更可靠");
    }
    updated=updated.substring(0,idx)+replace+updated.substring(idx+searchLen);
    log.append("块").append(i+1).append("(").append(mode).append("匹配) 已应用\n");
  }
  String validationErr=validationError(path,updated);
  if(validationErr!=null) throw new IllegalArgumentException("replace refused: "+validationErr+" for "+path);
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.config.replace","Java replace(diff): path="+path+" blocks="+blocks.size(),start);
  Path bak=target.resolveSibling(target.getFileName().toString()+".osagent.bak."+System.currentTimeMillis());
  try{
    Files.writeString(bak,cur,StandardCharsets.UTF_8);
    Files.writeString(target,updated,StandardCharsets.UTF_8);
  }catch(IOException e){ throw new IllegalArgumentException("replace failed: "+e); }
  String msg="==== 已替换(diff): "+path+" ("+blocks.size()+" 块) ====\n"+log+"==== 备份: "+bak+" ====";
  return javaOk("os.config.replace",msg,start);
}
/** 剥离 Markdown 代码块包裹（``` 开头/结尾），diff 被代码块包裹时自动去除 */
private String stripCodeFence(String raw){
  String t=raw.trim();
  if(!t.startsWith("```")) return raw;
  String[] lines=t.split("\n",-1);
  int s=0,e=lines.length;
  if(lines[0].trim().startsWith("```")) s=1;
  if(e>s && lines[e-1].trim().startsWith("```")) e=e-1;
  return String.join("\n",Arrays.copyOfRange(lines,s,e));
}
private boolean isSearchStart(String line){ return line.trim().matches("^[-<]{3,}\\s*SEARCH>?\\s*$"); }
private boolean isSearchEnd(String line){ return line.trim().matches("^={3,}\\s*$"); }
private boolean isReplaceEnd(String line){ return line.trim().matches("^[+>]{3,}\\s*REPLACE>?\\s*$"); }
/** 解析 SEARCH/REPLACE diff 为 (search, replace) 块列表，校验格式完整性 */
private List<String[]> parseReplaceDiff(String cleaned){
  List<String[]> blocks=new ArrayList<>();
  String[] lines=cleaned.split("\n",-1);
  int state=0; // 0=idle, 1=search, 2=replace
  List<String> searchBuf=new ArrayList<>();
  List<String> replaceBuf=new ArrayList<>();
  for(String line:lines){
    if(isSearchStart(line)){
      if(state!=0) throw new IllegalArgumentException("format_error: SEARCH 标记顺序错误（第 "+line+" 行）");
      state=1; searchBuf=new ArrayList<>(); continue;
    }
    if(isSearchEnd(line)){
      if(state!=1) throw new IllegalArgumentException("format_error: SEARCH 块未闭合或缺少 ======= 分隔符");
      state=2; replaceBuf=new ArrayList<>(); continue;
    }
    if(isReplaceEnd(line)){
      if(state!=2) throw new IllegalArgumentException("format_error: REPLACE 块未闭合");
      blocks.add(new String[]{String.join("\n",searchBuf),String.join("\n",replaceBuf)});
      state=0; continue;
    }
    if(state==1) searchBuf.add(line);
    else if(state==2) replaceBuf.add(line);
  }
  if(state!=0) throw new IllegalArgumentException("format_error: diff 块不完整，SEARCH/REPLACE 必须成对出现");
  return blocks;
}
/** 宽松匹配：忽略每行首尾空白逐行比较（容忍缩进差异）；返回 [字符起点, 匹配区域实际长度]，长度按文件实际行计算，避免 SEARCH 与文件空白数不同时截断错位；未找到返回 null */
private int[] findRelaxedMatchWithLen(String content,String search){
  String[] orig=content.split("\n",-1);
  String[] srch=search.split("\n",-1);
  if(srch.length==0||srch.length>orig.length) return null;
  String[] trimmedSearch=new String[srch.length];
  for(int i=0;i<srch.length;i++) trimmedSearch[i]=srch[i].trim();
  outer:
  for(int i=0;i<=orig.length-srch.length;i++){
    for(int j=0;j<srch.length;j++){
      if(!orig[i+j].trim().equals(trimmedSearch[j])) continue outer;
    }
    int charIndex=0;
    for(int k=0;k<i;k++) charIndex+=orig[k].length()+1;
    // 匹配区域长度：前 n-1 行各含行尾换行，最后一行取文件实际长度（不含尾换行，与 SEARCH 块语义一致）
    int len=0;
    for(int k=0;k<srch.length;k++){
      len+=orig[i+k].length();
      if(k<srch.length-1) len+=1;
    }
    return new int[]{charIndex,len};
  }
  return null;
}
/** 值级自动纠偏：在文件中查找与 oldText 最相似的"值"（如 <url>xxx</url> 的 xxx）。
 *  仅当相似度 >= 0.85（高度相似，如域名记错 mirrors vs repo）时返回该值在文件中的 [start,len]；
 *  只替换值部分、保留标签结构，防止替换破坏 XML/JSON 语法 */
private int[] findSimilarValueMatch(String content,String oldText){
  if(oldText==null||oldText.isBlank()) return null;
  String[] lines=content.split("\n",-1);
  double bestSim=0; int bestStart=-1, bestLen=0; int offset=0;
  for(String line:lines){
    String t=line.trim();
    if(!t.isEmpty()){
      String value=t;
      java.util.regex.Matcher m=java.util.regex.Pattern.compile("<[^>]+>([^<]+)</[^>]+>").matcher(t);
      if(m.find()) value=m.group(1).trim();
      if(!value.isEmpty()){
        double sim=charSimilarity(value,oldText);
        // 域名感知纠偏：oldText 与文件值均为点分 host（如 mirrors.huaweicloud.com vs repo.huaweicloud.com）时，
        // 编辑距离大（相似度 < 0.85）但公共域名后缀 >= 2 段，属于"域名记错"型高相似（换镜像源等场景），
        // 视为匹配只替换值部分，避免 Maven 镜像源替换因严格相似度阈值而失败
        if (sim < 0.85 && isHostLike(oldText) && isHostLike(value) && commonHostSuffix(value, oldText) >= 2) {
          sim = 0.86;
        }
        if(sim>bestSim){
          int vpos=line.indexOf(value);
          if(vpos>=0){
            bestSim=sim; bestStart=offset+vpos; bestLen=value.length();
          }
        }
      }
    }
    offset+=line.length()+1;
  }
  return bestSim>=0.85?new int[]{bestStart,bestLen}:null;
}
/** 提取字符串中的 host 部分：去协议/端口/路径（https://mirrors.huaweicloud.com/repo → mirrors.huaweicloud.com） */
private String hostOf(String s){
  if(s==null) return "";
  String t=s.trim();
  int scheme=t.indexOf("://");
  if(scheme>=0) t=t.substring(scheme+3);
  int slash=t.indexOf('/');
  if(slash>=0) t=t.substring(0,slash);
  int colon=t.indexOf(':');
  if(colon>=0) t=t.substring(0,colon);
  return t;
}
/** 是否为点分 host（域名/IP，无协议/路径/空白），如 mirrors.huaweicloud.com */
private boolean isHostLike(String s){
  String h=hostOf(s);
  return h.matches("[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+");
}
/** 两个字符串（取 host 部分）的公共域名后缀段数，如 mirrors.huaweicloud.com 与 repo.huaweicloud.com → 2 */
private int commonHostSuffix(String a,String b){
  String[] la=hostOf(a).split("\\.");
  String[] lb=hostOf(b).split("\\.");
  int common=0;
  int i=la.length-1, j=lb.length-1;
  while(i>=0 && j>=0 && la[i].equalsIgnoreCase(lb[j])){ common++; i--; j--; }
  return common;
}
/** 字符级相似度（0-1）：1 - 编辑距离/最大长度 */
private double charSimilarity(String a,String b){
  if(a==null||b==null) return 0;
  int maxLen=Math.max(a.length(),b.length());
  if(maxLen==0) return 1;
  return 1.0-(double)levenshtein(a,b)/maxLen;
}
/** 编辑距离（Levenshtein） */
private int levenshtein(String a,String b){
  int[] prev=new int[b.length()+1];
  int[] cur=new int[b.length()+1];
  for(int j=0;j<=b.length();j++) prev[j]=j;
  for(int i=1;i<=a.length();i++){
    cur[0]=i;
    for(int j=1;j<=b.length();j++){
      int cost=a.charAt(i-1)==b.charAt(j-1)?0:1;
      cur[j]=Math.min(Math.min(cur[j-1]+1,prev[j]+1),prev[j-1]+cost);
    }
    int[] tmp=prev; prev=cur; cur=tmp;
  }
  return prev[b.length()];
}
/** 生成便于 LLM 重试的文件片段提示：优先输出含 SEARCH 首行（trim 后）匹配或包含该文本的行上下文；找不到则输出文件开头片段。对应 replace_in_file 文档 7.4「失败时返回最新文件内容的相关片段，便于用户重试」 */
private String snippetAround(String content,String search){
  String firstLine=search.split("\n",-1)[0].trim();
  String[] lines=content.split("\n",-1);
  if(!firstLine.isEmpty()){
    for(int i=0;i<lines.length;i++){
      if(lines[i].trim().equals(firstLine)||lines[i].contains(firstLine)){
        int from=Math.max(0,i-1), to=Math.min(lines.length,i+4);
        StringBuilder sb=new StringBuilder("文件第"+(from+1)+"-"+to+"行片段：\n");
        for(int k=from;k<to;k++) sb.append(lines[k]).append("\n");
        return sb.toString();
      }
    }
  }
  StringBuilder sb=new StringBuilder("文件开头片段：\n");
  for(int k=0;k<Math.min(25,lines.length);k++) sb.append(lines[k]).append("\n");
  return sb.toString();
}
/** 校验配置文件合法性：XML/JSON 解析，不修改文件 */
private ToolCallResponse validateJava(Map<String,Object> a,long start){
  String path=safeConfigPath(String.valueOf(a.getOrDefault("path","")),false);
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.config.validate","Java validate: path="+path,start);
  Path p=firstExisting(path);
  if(!Files.exists(p)) throw new IllegalArgumentException("file not found: "+path);
  String content;
  try{ content=Files.readString(p,StandardCharsets.UTF_8); }catch(IOException e){ throw new IllegalArgumentException("read failed: "+e); }
  String label=validationLabel(path);
  if(label==null) return javaOk("os.config.validate","no built-in validator for extension: "+path,start);
  String err=validationError(path,content);
  if(err!=null) throw new IllegalArgumentException(label+" validation failed for "+path+": "+err);
  return javaOk("os.config.validate",label+" OK: "+path,start);
}
private String validationLabel(String path){
  String lower=path.toLowerCase(Locale.ROOT);
  if(lower.endsWith(".xml")) return "XML";
  if(lower.endsWith(".json")) return "JSON";
  if(lower.endsWith(".yaml")||lower.endsWith(".yml")) return "YAML";
  if(lower.endsWith(".properties")) return "Properties";
  return null;
}
private String validationError(String path,String content){
  String lower=path.toLowerCase(Locale.ROOT);
  if(lower.endsWith(".xml")){
    if(!isWellFormedXml(content)) return "invalid XML";
    return null;
  }
  if(lower.endsWith(".json")){
    try{ mapper.readTree(content); }catch(Exception e){ return "invalid JSON: "+e.getMessage(); }
    return null;
  }
  if(lower.endsWith(".yaml")||lower.endsWith(".yml")){
    try{ new org.yaml.snakeyaml.Yaml().load(content); }catch(Exception e){ return "invalid YAML: "+e.getMessage(); }
    return null;
  }
  if(lower.endsWith(".properties")){
    try{ java.util.Properties p=new java.util.Properties(); p.load(new StringReader(content)); }catch(Exception e){ return "invalid Properties: "+e.getMessage(); }
    return null;
  }
  return null;
}
/** 回滚配置：从备份恢复（自动找最新备份或指定 backup 参数），纯 Java 实现 */
private ToolCallResponse restoreJava(Map<String,Object> a,boolean canWrite,long start){
  String path=safeConfigPath(String.valueOf(a.getOrDefault("path","")),true);
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.config.restore","Java restore: path="+path,start);
  if(!canWrite) return dryBlockedResponse("os.config.restore",start);
  Path target=firstExisting(path);
  Path parent=target.getParent();
  if(parent==null) throw new IllegalArgumentException("bad path: "+path);
  String prefix=target.getFileName().toString()+".osagent.bak.";
  String bakArg=String.valueOf(a.getOrDefault("backup","")).trim();
  String logicalBak="";
  if(bakArg.isBlank()){
    try(var stream=Files.list(parent)){
      logicalBak=stream.map(q->q.getFileName().toString()).filter(n->n.startsWith(prefix)).max(Comparator.naturalOrder())
        .map(n->path+".osagent.bak."+n.substring(prefix.length())).orElse("");
    }catch(IOException e){ throw new IllegalArgumentException("backup not found"); }
  }else{
    logicalBak=logicalPath(bakArg);
  }
  if(logicalBak.isBlank()||logicalBak.equals("/")) throw new IllegalArgumentException("no backup found for "+path);
  if(!logicalBak.startsWith(path+".osagent.bak.")) throw new SecurityException("backup path not allowed: "+bakArg);
  Path bak=firstExisting(logicalBak);
  if(!Files.exists(bak)) throw new IllegalArgumentException("backup not found: "+logicalBak);
  try{ Files.copy(bak,target,StandardCopyOption.REPLACE_EXISTING); }catch(IOException e){ throw new IllegalArgumentException("restore failed: "+e); }
  String msg="==== 已从备份恢复: "+logicalBak+" ====";
  return javaOk("os.config.restore",msg,start);
}
/** 软件安装（os.pkg.install）：**不在运行时提权执行**，只产出可审计的变更单。
 *  理由：包管理器的 pre/post 脚本等价于任意 root 代码，任何"白名单某条 yum 命令"都是假白名单
 *  ——把它加进 sudoers 等于把 root 交给 Agent，这与需求 4「非必要不使用 root」直接冲突。
 *  因此这里按最小权限原则退化为"变更单"：给出精确命令、影响面与回滚方式，由人工或离线流程执行。 */
private ToolCallResponse pkgInstallTicketJava(Map<String,Object> a,long start){
  String pkg=String.valueOf(a.getOrDefault("pkg","")).trim();
  if(pkg.isBlank()) throw new IllegalArgumentException("pkg required");
  if(!pkg.matches("[A-Za-z0-9.\\-_+ ]+")) throw new SecurityException("bad pkg name");
  String mgr=Files.exists(Path.of("/usr/bin/dnf"))?"/usr/bin/dnf"
    :Files.exists(Path.of("/usr/bin/yum"))?"/usr/bin/yum"
    :Files.exists(Path.of("/usr/bin/apt-get"))?"/usr/bin/apt-get":null;
  List<String> pkgs=Arrays.stream(pkg.split(" ")).filter(s->!s.isBlank()).toList();
  if(isQemuView()&&Files.exists(Path.of("/opt/loongarch-rootfs/usr/bin/apt-get"))){
    return javaOk("os.pkg.install","==== 变更单：QEMU 模拟环境不支持在线安装 ====\n"
      +"宿主包管理器为 x86_64 二进制，在 loongarch 模拟器内无法执行（exit 127）。\n"
      +"须走 rootfs 隔离流程：下载 loong64 的 .deb 解包到 /opt/loongarch-rootfs，再经 qemu-loongarch64 运行。",start);
  }
  String cmd=(mgr==null?"<未探测到包管理器>":mgr)+" install -y "+String.join(" ",pkgs);
  String rollback=mgr==null?"-":(mgr.endsWith("apt-get")?mgr+" remove -y "+String.join(" ",pkgs):mgr+" remove -y "+String.join(" ",pkgs));
  String out=String.join("\n",List.of(
    "==== 变更单：软件安装（需人工执行）====",
    "目标软件包 : "+String.join(", ",pkgs),
    "建议命令   : sudo "+cmd,
    "回滚命令   : sudo "+rollback,
    "执行身份   : root（包脚本可执行任意代码）",
    "为何不自动执行：",
    "  按最小权限原则，运行时账户不持有包管理器的 root 授权。",
    "  包的 pre/post 脚本等价于任意 root 代码，无法用命令白名单收敛，",
    "  因此本动作只产出变更单，由运维人员在受控窗口执行或走离线镜像流程。",
    "执行后建议 : 用 os.package.list 复核安装结果，用 os.service.status 复核相关服务"));
  Map<String,Object> meta=new LinkedHashMap<>(normalize("os.pkg.install",out));
  meta.put("changeTicket",true);
  meta.put("command","sudo "+cmd);
  meta.put("rollback","sudo "+rollback);
  meta.put("packages",pkgs);
  meta.put("requiresManualExecution",true);
  return new ToolCallResponse("SUCCESS",0,limit(out),"",System.currentTimeMillis()-start,meta);
}

/** 异步任务注册表：taskId -> 运行中的进程与日志文件 */
private final ConcurrentHashMap<String,AsyncTask> tasks=new ConcurrentHashMap<>();
private record AsyncTask(Process p,String logFile,long start){}

/** 启动异步执行（输出实时写入日志文件），返回 taskId 供轮询拉取 */
public Map<String,Object> startAsync(ToolCallRequest r){
  Path logDir=Path.of(workdir,"logs");
  try{ Files.createDirectories(logDir); }catch(Exception ignored){}
  String taskId=UUID.randomUUID().toString().replace("-","");
  String logFile=logDir.resolve("run_"+r.runId()+"_"+r.toolName().replace('.','_')+"_"+taskId+".log").toString();
  boolean canWrite=tokens.isValid(r.executionToken(),r.runId(),r.toolName(),r.args());
  try{
    Map<String,Object> args=r.args()==null?Map.of():r.args();
    ToolCallResponse res=runJavaTool(r,args,canWrite,System.currentTimeMillis());
    if(res!=null){
      Map<String,Object> done=new LinkedHashMap<>();
      done.put("done",true);done.put("offset",0);done.put("lines","");done.put("durationMs",res.durationMs());
      done.put("status",res.status());done.put("exitCode",res.exitCode());done.put("stdout",res.stdout());done.put("stderr",res.stderr());
      return done;
    }
    List<String> cmd=build(r.toolName(),args,canWrite,r.template());
    Map<String,Object> dry=new LinkedHashMap<>();
    dry.put("done",true);dry.put("offset",0);dry.put("lines","");dry.put("durationMs",0);
    if(Boolean.TRUE.equals(args.get("dryRun"))){
      dry.put("status","DRY_RUN");dry.put("exitCode",0);dry.put("stdout","DRY_RUN: "+String.join(" ",cmd));dry.put("stderr","");
      return dry;
    }
    ProcessBuilder pb=new ProcessBuilder(cmd);
    pb.redirectOutput(ProcessBuilder.Redirect.appendTo(Path.of(logFile).toFile()));
    pb.redirectError(ProcessBuilder.Redirect.appendTo(Path.of(logFile).toFile()));
    Process p=pb.start();
    tasks.put(taskId,new AsyncTask(p,logFile,System.currentTimeMillis()));
    return Map.of("taskId",taskId,"logFile",logFile);
  }catch(Exception e){ return Map.of("error",e.getMessage()); }
}

/** 轮询异步任务：返回自 offset 起的新日志行；进程结束时附带最终结果 */
public Map<String,Object> pollAsync(String taskId,long offset){
  AsyncTask t=tasks.get(taskId);
  if(t==null) return Map.of("done",true,"error","task not found","offset",0,"lines","");
  String content="";
  try{ content=Files.readString(Path.of(t.logFile)); }catch(Exception ignored){}
  int len=content.length();
  String lines=offset>=len?"":content.substring((int)Math.min(offset,len));
  boolean alive=t.p.isAlive();
  Map<String,Object> r=new LinkedHashMap<>();
  r.put("done",!alive);r.put("offset",(long)len);r.put("lines",lines);
  if(!alive){
    r.put("status",t.p.exitValue()==0?"SUCCESS":"FAILED");
    r.put("exitCode",t.p.exitValue());
    r.put("stdout",limit(content));
    r.put("stderr","");
    r.put("durationMs",System.currentTimeMillis()-t.start);
    tasks.remove(taskId);
  }
  return r;
}
/** 从命令模板生成执行命令，替换 {argName} 占位符 */
 private List<String> fromTemplate(String tpl, Map<String,Object> args) {
   if(tpl.indexOf('\n')>=0||tpl.indexOf('\r')>=0||tpl.matches(".*[;|&<>`$()].*")){
     throw new SecurityException("命令模板禁止 shell 控制符");
   }
   List<String> parsed=parseArgv(tpl);
   List<String> command=new ArrayList<>();
   for(String item:parsed){
     String value=item;
     for(Map.Entry<String,Object> e:args.entrySet()){
       value=value.replace("{"+e.getKey()+"}",String.valueOf(e.getValue()));
     }
     if(value.matches(".*\\{[^}]+}.*")) throw new IllegalArgumentException("命令模板存在未绑定参数: "+value);
     command.add(value);
   }
   if(command.isEmpty()) throw new IllegalArgumentException("命令模板为空");
   String executable=command.get(0);
   // 注册表中的模板可以写可迁移的命令名（如 systemctl/cat），但绝不交给 shell。
   // 只在固定系统 PATH 中解析为绝对路径，再继续用 ProcessBuilder(argv) 执行。
   if(!executable.startsWith("/")){
     if(!executable.matches("[A-Za-z0-9._-]+"))
       throw new SecurityException("命令模板可执行文件名非法: "+executable);
     Path resolved=null;
     for(String dir:List.of("/usr/local/sbin","/usr/local/bin","/usr/sbin","/usr/bin","/sbin","/bin")){
       Path candidate=Path.of(dir,executable);
       if(Files.isRegularFile(candidate)&&Files.isExecutable(candidate)){
         resolved=candidate; break;
       }
     }
     if(resolved==null) throw new SecurityException("命令模板可执行文件不存在: "+executable);
     executable=resolved.toString();
     command.set(0,executable);
   }
   if(!Files.isRegularFile(Path.of(executable))||!Files.isExecutable(Path.of(executable)))
     throw new SecurityException("命令模板首项不是可执行文件: "+executable);
   assertTemplateExecutableAllowed(executable);
    assertTemplateCommandReadOnly(command);
   return command;
 }

 /** 模板可执行文件目录白名单：模板注册是管理员操作，但仍不允许把任意路径下的程序当成工具，
  *  否则"注册一个工具"就成了绕过工具白名单的合法通道。 */
 private static final List<String> TEMPLATE_BIN_DIRS=List.of("/usr/local/sbin","/usr/local/bin","/usr/sbin","/usr/bin","/sbin","/bin");
 /** 禁止把解释器/提权器当作模板首项：{参数} 替换只能填充单个 argv 元素，
  *  但 `bash -c {cmd}` 这类模板会把整段字符串交给 shell，等于重新打开命令注入面；
  *  sudo/su 则会把模板变成任意提权入口。二者都必须在注册与执行两处拒绝。 */
 static final List<String> TEMPLATE_DENY_BINARIES=List.of(
   "sh","bash","dash","zsh","ksh","csh","tcsh","fish","env","xargs","nohup","setsid","timeout","nice","ionice","stdbuf","script",
   "sudo","su","runuser","doas","pkexec","chroot","unshare","nsenter","systemd-run",
   "python","python2","python3","perl","ruby","php","node","lua","tclsh","expect","awk","gawk","mawk","sed","ed","vi","vim","emacs","find","tee");
  static final Set<String> TEMPLATE_MUTATING_BINARIES=Set.of(
    "rm","unlink","rmdir","mv","cp","install","truncate","dd","touch","mkdir",
    "chmod","chown","chgrp","setfacl","setcap","kill","pkill","killall",
    "reboot","shutdown","poweroff","halt","mount","umount","fdisk","parted",
    "dnf","yum","apt","apt-get","dpkg","rpm","tee","tar","gzip","gunzip");
  static final Set<String> SYSTEMCTL_READ_VERBS=Set.of(
    "status","show","is-active","is-enabled","is-failed","list-units","list-unit-files");
 static void assertTemplateExecutableAllowed(String executable){
   Path p=Path.of(executable).normalize();
   String base=p.getFileName()==null?"":p.getFileName().toString();
   String baseNoVer=base.replaceAll("[0-9.]+$","");
   if(TEMPLATE_DENY_BINARIES.contains(base)||TEMPLATE_DENY_BINARIES.contains(baseNoVer))
     throw new SecurityException("命令模板禁止使用解释器/提权器作为首项: "+base
       +"（它会把模板参数变成可执行代码或任意提权入口；请注册具体的运维命令，如 systemctl/nginx/cat）");
   String parent=p.getParent()==null?"":p.getParent().toString();
   if(!TEMPLATE_BIN_DIRS.contains(parent))
     throw new SecurityException("命令模板可执行文件必须位于系统目录 "+TEMPLATE_BIN_DIRS+"，实际: "+executable);
 }
  static void assertTemplateCommandReadOnly(List<String> command){
    if(command==null||command.isEmpty()) throw new SecurityException("命令模板为空");
    Path p=Path.of(command.get(0)).normalize();
    String base=p.getFileName()==null?"":p.getFileName().toString().toLowerCase(Locale.ROOT);
    if(TEMPLATE_MUTATING_BINARIES.contains(base)||base.matches("mkfs(\\..+)?"))
      throw new SecurityException("自定义命令模板仅允许只读查询，禁止状态变更命令: "+base);
    if("systemctl".equals(base)){
      if(command.size()<2||!SYSTEMCTL_READ_VERBS.contains(command.get(1).toLowerCase(Locale.ROOT)))
        throw new SecurityException("systemctl 模板仅允许只读子命令 "+SYSTEMCTL_READ_VERBS);
    }
    if("service".equals(base))
      throw new SecurityException("service 模板可能改变服务状态；请使用内置类型化工具并走审批");
  }

 private List<String> parseArgv(String input){
   List<String> out=new ArrayList<>();
   StringBuilder token=new StringBuilder();
   boolean single=false,dbl=false,escaped=false,started=false;
   for(int i=0;i<input.length();i++){
     char c=input.charAt(i);
     if(escaped){ token.append(c); escaped=false; started=true; continue; }
     if(c=='\\'&&!single){ escaped=true; started=true; continue; }
     if(c=='\''&&!dbl){ single=!single; started=true; continue; }
     if(c=='\"'&&!single){ dbl=!dbl; started=true; continue; }
     if(Character.isWhitespace(c)&&!single&&!dbl){
       if(started){ out.add(token.toString()); token.setLength(0); started=false; }
       continue;
     }
     token.append(c); started=true;
   }
   if(escaped||single||dbl) throw new IllegalArgumentException("命令模板引号或转义不完整");
   if(started) out.add(token.toString());
   return out;
 }
/** 纯 Java 大文件扫描：不依赖外部 find，支持 QEMU /proc/1/root 双视图 */
private ToolCallResponse findLargeJava(Map<String,Object> a,long start){
  String requested=String.valueOf(a.getOrDefault("path","/var/log")).trim();
  List<String> paths="/".equals(requested)
    ? List.of("/var","/tmp","/home","/opt")
    : List.of(safeReadPath(requested));
  int min=toInt(a.getOrDefault("minSizeMb",100),10,102400);
  int depth=toInt(a.getOrDefault("maxDepth",4),1,6);
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.disk.find_large_files","Java find: path="+String.join(",",paths)+" minSizeMb="+min+" maxDepth="+depth,start);
  long minBytes=min*1024L*1024L;
  List<Map.Entry<String,Long>> hits=new ArrayList<>();
  for(String path:paths){
    String allowed=safeReadPath(path);
    Path root=realPath(allowed);
    if(!Files.isDirectory(root)) throw new IllegalArgumentException("not a directory: "+allowed);
    try{
      Files.walkFileTree(root, Set.of(), depth, new SimpleFileVisitor<>(){
        @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs){
          if(attrs.isRegularFile()&&attrs.size()>=minBytes){
            String logical=file.toString();
            if(isQemuView()&&logical.startsWith("/proc/1/root")) logical=logical.substring("/proc/1/root".length());
            hits.add(Map.entry(logical,attrs.size()));
          }
          return FileVisitResult.CONTINUE;
        }
        @Override public FileVisitResult visitFileFailed(Path file,IOException exc){ return FileVisitResult.CONTINUE; }
      });
    }catch(IOException e){ throw new IllegalArgumentException("find failed for "+allowed+": "+e); }
  }
  hits.sort((x,y)->Long.compare(y.getValue(),x.getValue()));
  List<String> out=new ArrayList<>();
  for(int i=0;i<Math.min(hits.size(),200);i++){
    Map.Entry<String,Long> e=hits.get(i);
    out.add(e.getValue()+"\t"+e.getKey());
  }
  String text=out.isEmpty()?"(no files)":String.join("\n",out);
  return javaOk("os.disk.find_large_files",text,start);
}
private record ProcInfo(String pid,String ppid,String user,String state,double pcpu,double pmem,String cmd){}
private ToolCallResponse processListJava(boolean zombiesOnly,long start){
  long totalMem=totalMemBytes();
  Map<String,long[]> before=new HashMap<>();
  long totalBefore=cpuTotalTicks();
  Path proc=procRoot();
  try(var ds=Files.newDirectoryStream(proc)){
    for(Path d:ds){
      String pid=d.getFileName().toString();
      if(!pid.chars().allMatch(Character::isDigit)) continue;
      long[] ticks=procTicks(pid);
      if(ticks!=null) before.put(pid,ticks);
    }
  }catch(IOException ignored){}
  try{ Thread.sleep(150); }catch(InterruptedException e){ Thread.currentThread().interrupt(); }
  long totalAfter=cpuTotalTicks();
  double elapsed=0.15;
  List<ProcInfo> procs=new ArrayList<>();
  try(var ds=Files.newDirectoryStream(proc)){
    for(Path d:ds){
      String pid=d.getFileName().toString();
      if(!pid.chars().allMatch(Character::isDigit)) continue;
      try{
        String stat=Files.readString(proc.resolve(pid).resolve("stat"),StandardCharsets.UTF_8);
        int close=stat.lastIndexOf(')');
        if(close<0) continue;
        String comm=stat.substring(stat.indexOf('(')+1,close);
        String[] f=stat.substring(close+2).trim().split("\\s+");
        if(f.length<23) continue;
        String state=f[0];
        if(zombiesOnly&&!"Z".equals(state)) continue;
        String ppid=f[1];
        long utime=Long.parseLong(f[11]);
        long stime=Long.parseLong(f[12]);
        long rss=Long.parseLong(f[21]);
        double pcpu=0;
        long[] tb=before.get(pid);
        if(tb!=null&&totalAfter>totalBefore){
          long dt=(utime+stime)-(tb[0]+tb[1]);
          if(dt>0) pcpu=dt/elapsed;
        }
        double pmem=totalMem>0?rss*4096.0*100.0/totalMem:0;
        procs.add(new ProcInfo(pid,ppid,uidToUser(pid),state,pcpu,pmem,readCmdline(pid,comm)));
      }catch(Exception ignored){}
    }
  }catch(IOException ignored){}
  procs.sort((x,y)->Double.compare(y.pcpu(),x.pcpu()));
  List<String> out=new ArrayList<>();
  for(int i=0;i<Math.min(procs.size(),500);i++){
    ProcInfo p=procs.get(i);
    out.add(String.format("%s %s %s %s %5.1f %5.1f %s",p.pid(),p.ppid(),p.user(),p.state(),p.pcpu(),p.pmem(),p.cmd()));
  }
  String empty=zombiesOnly?"(no zombie processes)":"(no processes)";
  return javaOk(zombiesOnly?"os.process.zombie_scan":"os.process.list",out.isEmpty()?empty:String.join("\n",out),start);
}
private long cpuTotalTicks(){
  try{
    for(String line:Files.readAllLines(procRoot().resolve("stat"),StandardCharsets.UTF_8)){
      if(line.startsWith("cpu ")){
        String[] p=line.trim().split("\\s+");
        long t=0;
        for(int i=1;i<p.length;i++) t+=Long.parseLong(p[i]);
        return t;
      }
    }
  }catch(Exception ignored){}
  return 0;
}
private long[] procTicks(String pid){
  try{
    String s=Files.readString(procRoot().resolve(pid).resolve("stat"),StandardCharsets.UTF_8);
    int close=s.lastIndexOf(')');
    String[] f=s.substring(close+2).trim().split("\\s+");
    return new long[]{Long.parseLong(f[11]),Long.parseLong(f[12])};
  }catch(Exception e){ return null; }
}
private String readCmdline(String pid,String fallback){
  try{
    String s=Files.readString(procRoot().resolve(pid).resolve("cmdline"),StandardCharsets.UTF_8).replace('\0',' ').trim();
    return s.isEmpty()?fallback:s;
  }catch(Exception e){ return fallback; }
}
private String uidToUser(String pid){
  try{
    for(String line:Files.readAllLines(procRoot().resolve(pid).resolve("status"),StandardCharsets.UTF_8)){
      if(line.startsWith("Uid:")){
        String[] p=line.trim().split("\\s+");
        if(p.length>1) return passwdMap().getOrDefault(p[1],p[1]);
        break;
      }
    }
  }catch(Exception ignored){}
  return "?";
}
private Map<String,String> passwdMap(){
  Map<String,String> m=new HashMap<>();
  try{
    Path p=isQemuView()?Path.of("/proc/1/root/etc/passwd"):Path.of("/etc/passwd");
    for(String line:Files.readAllLines(p,StandardCharsets.UTF_8)){
      String[] f=line.split(":");
      if(f.length>2) m.put(f[2],f[0]);
    }
  }catch(Exception ignored){}
  return m;
}
/** 系统用户列表（os.system.users）：读取 /etc/passwd，输出用户名/UID/GID/主目录/Shell。
 *  敏感信息工具——后端按 executor_account=agent_ops 注册，仅具备 tool:exec:change 权限的账号（管理员/操作员）可调用 */
private ToolCallResponse usersJava(long start){
  List<String> out=new ArrayList<>();
  Path p=isQemuView()?Path.of("/proc/1/root/etc/passwd"):Path.of("/etc/passwd");
  if(!Files.exists(p)) return new ToolCallResponse("FAILED",1,"","file not found: /etc/passwd",System.currentTimeMillis()-start,Map.of("error","/etc/passwd not found"));
  out.add(String.format("%-20s %8s %8s %-24s %s","USER","UID","GID","HOME","SHELL"));
  try{
    for(String line:Files.readAllLines(p,StandardCharsets.UTF_8)){
      if(line.isBlank()||line.startsWith("#")) continue;
      String[] f=line.split(":");
      if(f.length<7) continue;
      String user=f[0], uid=f[2], gid=f[3], home=f[5], shell=f[6];
      // 跳过伪用户标记（nologin/false），保留真实登录用户 + 系统账户
      boolean loginShell=!(shell.endsWith("nologin")||shell.endsWith("/false"));
      out.add(String.format("%-20s %8s %8s %-24s %s%s",user,uid,gid,home,shell,loginShell?"":" (nologin)"));
    }
  }catch(Exception e){
    return new ToolCallResponse("FAILED",1,"",e.getMessage(),System.currentTimeMillis()-start,Map.of("error",e.getMessage()));
  }
  return javaOk("os.system.users",String.join("\n",out),start);
}
/** nginx 配置语法检查（nginx -t）：QEMU 用户态模拟下本 JVM 无法 spawn 子进程（spawn helper exit 127），
 *  由宿主机原生 tool-proxy（127.0.0.1:18091）代为执行 qemu 包装的 nginx -t。 */
private ToolCallResponse nginxTestJava(ToolCallRequest r,long start){
  if (!isQemuView()) {
    // 只用 sudoers 白名单里的那一个 nginx 绝对路径；换机器由安装脚本按 command -v 重新生成，二者始终同源
    List<String> cmd=List.of("/usr/bin/sudo","-n","/usr/sbin/nginx","-t");
    return privileged("nginx.test", Map.of(), cmd, "os.nginx.test_config", Map.of(), r.executionToken(), start);
  }
  return proxyCall("os.nginx.test_config", Map.of(), start);
}
/** 调用宿主机 tool-proxy 执行需要外部命令的工具（qemu 模拟进程无法 spawn 子进程） */
private ToolCallResponse proxyCall(String tool, Map<String,Object> args, long start){
  return proxyCall(tool, args, start, null);
}
/** 调用宿主机 tool-proxy：内置工具走固定实现；命令模板类工具把 build() 生成的命令列表交给 proxy 用 QEMU 包装执行 */
private ToolCallResponse proxyCall(String tool, Map<String,Object> args, long start, List<String> command){
  try {
    Map<String,Object> req = new LinkedHashMap<>();
    req.put("tool", tool);
    req.put("args", args);
    if (command != null && !command.isEmpty()) req.put("command", command);
    String payload = mapper.writeValueAsString(req);
    java.net.HttpURLConnection conn = (java.net.HttpURLConnection) java.net.URI.create("http://127.0.0.1:18091/exec").toURL().openConnection();
    conn.setRequestMethod("POST");
    conn.setConnectTimeout(5000);
    conn.setReadTimeout(60000);
    conn.setDoOutput(true);
    conn.setRequestProperty("Content-Type", "application/json");
    try (java.io.OutputStream os = conn.getOutputStream()) {
      os.write(payload.getBytes(StandardCharsets.UTF_8));
    }
    int code = conn.getResponseCode();
    String body = new String(conn.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    @SuppressWarnings("unchecked")
    Map<String,Object> res = mapper.readValue(body, Map.class);
    String status = String.valueOf(res.getOrDefault("status", code == 200 ? "SUCCESS" : "FAILED"));
    String out = String.valueOf(res.getOrDefault("stdout", ""));
    String err = String.valueOf(res.getOrDefault("stderr", ""));
    int exit = ((Number) res.getOrDefault("exitCode", 0)).intValue();
    String bodyText = out.isEmpty() ? err : out;
    // 工具不在 tool-proxy 白名单：返回可识别的"需加白名单"标记，由后端发起前端"添加/拒绝"确认
    if (Boolean.TRUE.equals(res.get("notAllowed")) || "NOT_ALLOWED".equals(status)) {
      Map<String,Object> meta = new LinkedHashMap<>(normalize(tool, bodyText));
      meta.put("requiresWhitelist", true);
      meta.put("whitelistTool", tool);
      return new ToolCallResponse("NOT_ALLOWED", exit, limit(out), limit(err),
          System.currentTimeMillis() - start, meta);
    }
    return new ToolCallResponse("SUCCESS".equals(status) ? "SUCCESS" : status, exit, limit(out), limit(err),
        System.currentTimeMillis() - start, normalize(tool, bodyText));
  } catch (Exception e) {
    return new ToolCallResponse("FAILED", 1, "", "tool-proxy unavailable: " + e.getMessage(),
        System.currentTimeMillis() - start, Map.of("error", e.getMessage()));
  }
}
/** 向宿主机 tool-proxy 添加工具白名单（持久化），供前端"一键添加"后重试 */
public Map<String,Object> proxyWhitelistAdd(String tool){
  try {
    String payload = mapper.writeValueAsString(Map.of("tool", tool));
    java.net.HttpURLConnection conn = (java.net.HttpURLConnection) java.net.URI.create("http://127.0.0.1:18091/whitelist").toURL().openConnection();
    conn.setRequestMethod("POST");
    conn.setConnectTimeout(5000);
    conn.setReadTimeout(10000);
    conn.setDoOutput(true);
    conn.setRequestProperty("Content-Type", "application/json");
    try (java.io.OutputStream os = conn.getOutputStream()) {
      os.write(payload.getBytes(StandardCharsets.UTF_8));
    }
    int code = conn.getResponseCode();
    String body = new String(conn.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    @SuppressWarnings("unchecked")
    Map<String,Object> res = mapper.readValue(body, Map.class);
    return res;
  } catch (Exception e) {
    return Map.of("ok", false, "error", e.getMessage());
  }
}
/** 非 QEMU 环境直接跑进程（通用小工具） */
private ToolCallResponse runProcess(List<String> cmd, String tool, long start){
  try {
    ProcessBuilder pb = new ProcessBuilder(cmd);
    Process p = pb.start();
    boolean ok = p.waitFor(30, TimeUnit.SECONDS);
    if (!ok) {
      p.destroyForcibly();
      return new ToolCallResponse("TIMEOUT", 124, "", "timeout", System.currentTimeMillis() - start, Map.of());
    }
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
    int code = p.exitValue();
    String body = out.isEmpty() ? err : out;
    return new ToolCallResponse(code == 0 ? "SUCCESS" : "FAILED", code, limit(body), limit(err),
        System.currentTimeMillis() - start, normalize(tool, body));
  } catch (Exception e) {
    return new ToolCallResponse("FAILED", 1, "", e.getMessage(), System.currentTimeMillis() - start, Map.of("error", e.getMessage()));
  }
}
private long totalMemBytes(){
  try{
    for(String line:Files.readAllLines(Path.of("/proc/meminfo"),StandardCharsets.UTF_8)){
      if(line.startsWith("MemTotal:")){
        String[] p=line.trim().split("\\s+");
        if(p.length>1) return Long.parseLong(p[1])*1024L;
      }
    }
  }catch(Exception ignored){}
  try{ return ((com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean()).getTotalPhysicalMemorySize(); }catch(Exception e){ return 0; }
}
private String humanBytes(long v){
  if(v>=1L<<30) return String.format("%.1fG",v/(double)(1L<<30));
  if(v>=1L<<20) return String.format("%.1fM",v/(double)(1L<<20));
  if(v>=1L<<10) return String.format("%.1fK",v/(double)(1L<<10));
  return v+"B";
}
private ToolCallResponse netPortsJava(long start){
  Map<String,String> inodePid=new HashMap<>();
  Map<String,String> inodeCmd=new HashMap<>();
  Path proc=procRoot();
  try(var ds=Files.newDirectoryStream(proc)){
    for(Path d:ds){
      String pid=d.getFileName().toString();
      if(!pid.chars().allMatch(Character::isDigit)) continue;
      try(var fds=Files.newDirectoryStream(proc.resolve(pid).resolve("fd"))){
        for(Path fd:fds){
          try{
            String t=Files.readSymbolicLink(fd).toString();
            if(t.startsWith("socket:[")){
              String inode=t.substring("socket:[".length(),t.length()-1);
              inodePid.putIfAbsent(inode,pid);
              inodeCmd.putIfAbsent(inode,readCmdline(pid,""));
            }
          }catch(Exception ignored){}
        }
      }catch(Exception ignored){}
    }
  }catch(Exception ignored){}
  List<String> out=new ArrayList<>();
  parsePortFile("/proc/net/tcp","tcp",true,inodePid,inodeCmd,out);
  parsePortFile("/proc/net/tcp6","tcp6",true,inodePid,inodeCmd,out);
  parsePortFile("/proc/net/udp","udp",false,inodePid,inodeCmd,out);
  parsePortFile("/proc/net/udp6","udp6",false,inodePid,inodeCmd,out);
  // 端口清单全部来自 /proc 解析，不需要任何提权。
  // 他人进程的 pid 归属对受限账户不可见时显式标注为 pid=-，而不是为了补全 pid 去 sudo ss —
  // 「为看一个字段而提权」不符合最小权限原则，宁可如实标注覆盖范围。
  long unknown=out.stream().filter(line->line.contains(" pid=- ")).count();
  if(!out.isEmpty()&&unknown>0)
    out.add("(说明："+unknown+" 条记录的 pid 归属对当前受限账户不可见，端口与监听地址已完整列出)");
  return javaOk("os.net.ports",out.isEmpty()?"(no listening ports)":String.join("\n",out),start);
}
private void parsePortFile(String file,String proto,boolean tcpOnlyListen,Map<String,String> inodePid,Map<String,String> inodeCmd,List<String> out){
  try{
    List<String> lines=Files.readAllLines(Path.of(file),StandardCharsets.UTF_8);
    for(int i=1;i<lines.size();i++){
      String[] f=lines.get(i).trim().split("\\s+");
      if(f.length<10) continue;
      String st=f[3];
      if(tcpOnlyListen&&!"0A".equals(st)) continue;
      if(!tcpOnlyListen&&!"07".equals(st)) continue;
      String local=f[1];
      int colon=local.lastIndexOf(':');
      if(colon<0) continue;
      String addr=fmtNetAddr(local.substring(0,colon),file.endsWith("6"));
      int port=Integer.parseInt(local.substring(colon+1),16);
      String uid=f[7];
      String inode=f[9];
      String pid=inodePid.getOrDefault(inode,"-");
      String cmd=inodeCmd.getOrDefault(inode,"-");
      String host=addr.contains(":")?"["+addr+"]:"+port:addr+":"+port;
      out.add(String.format("%s %s uid=%s pid=%s cmd=%s inode=%s",proto,host,uid,pid,cmd,inode));
    }
  }catch(Exception ignored){}
}
private String fmtNetAddr(String hex,boolean v6){
  try{
    if(!v6){
      long v=Long.parseLong(hex,16);
      return (v&0xff)+"."+((v>>8)&0xff)+"."+((v>>16)&0xff)+"."+((v>>24)&0xff);
    }
    byte[] b=new byte[16];
    for(int g=0;g<8;g++){
      int v=Integer.parseInt(hex.substring(g*4,g*4+4),16);
      b[g*2]=(byte)(v&0xff);
      b[g*2+1]=(byte)((v>>8)&0xff);
    }
    return InetAddress.getByAddress(b).getHostAddress();
  }catch(Exception e){ return "?"; }
}
private ToolCallResponse compressJava(Map<String,Object> a,boolean canWrite,long start){
  String path=safeGenericPath(String.valueOf(a.getOrDefault("path","")),true);
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.compress","Java gzip: path="+path,start);
  if(!canWrite) return dryBlockedResponse("os.file.compress",start);
  Path p=realPath(path);
  if(!Files.isRegularFile(p)) throw new IllegalArgumentException("file not found: "+path);
  Path gz=Path.of(p.toString()+".gz");
  try(InputStream in=Files.newInputStream(p); GZIPOutputStream out=new GZIPOutputStream(Files.newOutputStream(gz))){ in.transferTo(out); }
  catch(IOException e){ throw new IllegalArgumentException("compress failed: "+e); }
  return javaOk("os.file.compress","==== 已压缩: "+path+" -> "+path+".gz ====",start);
}
private ToolCallResponse deleteJava(ToolCallRequest r,Map<String,Object> a,boolean canWrite,long start){
  String path=safeGenericPath(String.valueOf(a.getOrDefault("path","")),true);
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.delete","Java delete: path="+path,start);
  if(!canWrite) return dryBlockedResponse("os.file.delete",start);
  Path p=realPath(path);
  if(!Files.exists(p)) throw new IllegalArgumentException("file not found: "+path+PATH_HINT);
  try{ Files.deleteIfExists(p); }
  catch(AccessDeniedException e){
    // 运行账户对系统日志目录没有写权限（这是对的：/var/log 属 root）。
    // 归档日志的清理走受控 helper：固定程序 + 内部再校验"仅轮转日志、非数据库日志"，
    // 而不是给运行账户放开 /var/log 写权限或通用 rm 的 sudo。
    String logical=logicalPath(path);
    if(isArchivedLogPath(logical)) return purgeArchivedLog(logical,a,r.executionToken(),start);
    throw new SecurityException("delete failed: 运行账户无权删除 "+path
      +"（最小权限设计：仅 /var/log 下的轮转日志可经受控 helper 清理，其余系统路径不开放）");
  }
  catch(IOException e){ throw new IllegalArgumentException("delete failed: "+e); }
  return javaOk("os.file.delete","==== 已删除: "+path+" ====",start);
}
/** 归档日志清理：交给固定程序 /usr/local/libexec/os-agent-logpurge（或 actiond），
 *  该程序自身再次校验路径形态与数据库日志排除，OS 侧构成第二道防线。 */
private ToolCallResponse purgeArchivedLog(String path,Map<String,Object> toolArgs,String token,long start){
  ToolCallResponse res=privileged("log.purge",Map.of("path",path),
    List.of("/usr/bin/sudo","-n","/usr/local/libexec/os-agent-logpurge","--delete",path),
    "os.file.delete",toolArgs,token,start);
  if("SUCCESS".equals(res.status()))
    return javaOk("os.file.delete","==== 已删除归档日志: "+path+" ====\n（经受控 helper 执行，运行账户本身对 /var/log 无写权限）",start);
  return res;
}
/** lsof 的受控等价：反查哪些进程正持有指定文件（读 /proc/<pid>/fd 符号链接，纯 Java，无需提权）。
 *  受限账户只能看到自身可见的进程，看不到的部分会在输出中显式标注，不伪装成"无人占用"。 */
private ToolCallResponse openByJava(Map<String,Object> a,long start){
  String target=String.valueOf(a.getOrDefault("path",a.getOrDefault("target",""))).trim();
  if(target.isBlank()) throw new IllegalArgumentException("path required");
  String want=safeReadPath(target);
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.openby","Java openby: path="+want,start);
  Path proc=realPath("/proc");
  List<String> out=new ArrayList<>();
  int denied=0,scanned=0;
  try(DirectoryStream<Path> ds=Files.newDirectoryStream(proc)){
    for(Path d:ds){
      String pid=d.getFileName().toString();
      if(!pid.chars().allMatch(Character::isDigit)) continue;
      scanned++;
      Path fdDir=d.resolve("fd");
      if(!Files.isReadable(fdDir)){ denied++; continue; }
      String cmd="";
      try{ cmd=Files.readString(d.resolve("comm"),StandardCharsets.UTF_8).trim(); }catch(Exception ignored){}
      try(DirectoryStream<Path> fds=Files.newDirectoryStream(fdDir)){
        for(Path fd:fds){
          try{
            String link=Files.readSymbolicLink(fd).toString();
            if(link.equals(want)||link.equals(want+" (deleted)")){
              String user="?";
              try{ user=String.valueOf(Files.getOwner(d).getName()); }catch(Exception ignored){}
              out.add("pid="+pid+" user="+user+" comm="+cmd+" fd="+fd.getFileName()+" -> "+link);
            }
          }catch(Exception ignored){}
        }
      }catch(Exception ignored){ denied++; }
    }
  }catch(IOException e){ throw new IllegalArgumentException("scan /proc failed: "+e); }
  StringBuilder sb=new StringBuilder();
  sb.append("target=").append(want).append('\n');
  sb.append(out.isEmpty()?"(当前可见范围内无进程持有该文件)":String.join("\n",out));
  if(denied>0) sb.append("\n(说明：").append(denied).append("/").append(scanned)
    .append(" 个进程的 fd 目录对当前受限账户不可读，结论仅覆盖可见范围)");
  Map<String,Object> meta=new LinkedHashMap<>(normalize("os.file.openby",sb.toString()));
  meta.put("holders",out.size());
  meta.put("unreadableProcesses",denied);
  meta.put("path",want);
  return new ToolCallResponse("SUCCESS",0,limit(sb.toString()),"",System.currentTimeMillis()-start,meta);
}
/** 递归删除目录树（rm -rf 的受控等价）：高危写操作，需审批 + 白名单；禁止删除系统关键目录；
 *  支持 dryRun 预览文件数/总大小；先删文件再删目录（深度优先），任一失败即中止并报告已删数量 */
private ToolCallResponse rmtreeJava(Map<String,Object> a,boolean canWrite,long start){
  String path=safeGenericPath(String.valueOf(a.getOrDefault("path","")),true);
  String s=logicalPath(path);
  if(s.equals("/")||s.equals("/root")||s.equals("/home")||s.equals("/opt")||s.equals("/usr")
     ||s.equals("/etc")||s.equals("/var")||s.equals("/tmp")||s.equals("/data")||s.equals("/boot")
     ||s.equals("/bin")||s.equals("/sbin")||s.equals("/lib")||s.equals("/lib64")||s.equals("/srv")
     ||s.contains("/var/lib/opengauss")||s.contains("pg_wal"))
    throw new SecurityException("os.file.rmtree 禁止删除系统关键目录: "+path);
  Path p=realPath(path);
  if(!Files.exists(p)) throw new IllegalArgumentException("not found: "+path+PATH_HINT);
  if(!Files.isDirectory(p)) throw new IllegalArgumentException("not a directory: "+path);
  // dryRun：预览将删除的文件数与总大小
  if(Boolean.TRUE.equals(a.get("dryRun"))){
    long[] cnt={0}; long[] bytes={0};
    try{
      Files.walkFileTree(p, new SimpleFileVisitor<>(){
        @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs){
          if(attrs.isRegularFile()){ cnt[0]++; bytes[0]+=attrs.size(); }
          return FileVisitResult.CONTINUE;
        }
        @Override public FileVisitResult visitFileFailed(Path file,IOException exc){ return FileVisitResult.CONTINUE; }
      });
    }catch(IOException e){ throw new IllegalArgumentException("rmtree walk failed: "+e); }
    return javaDry("os.file.rmtree","Java rmtree(dry): path="+path+" files="+cnt[0]+" size="+humanSize(bytes[0]),start);
  }
  if(!canWrite) return dryBlockedResponse("os.file.rmtree",start);
  List<Path> files=new ArrayList<>();
  List<Path> dirs=new ArrayList<>();
  try{
    Files.walkFileTree(p, new SimpleFileVisitor<>(){
      @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs){ files.add(file); return FileVisitResult.CONTINUE; }
      @Override public FileVisitResult postVisitDirectory(Path dir,IOException exc){ dirs.add(dir); return FileVisitResult.CONTINUE; }
      @Override public FileVisitResult visitFileFailed(Path file,IOException exc){ return FileVisitResult.CONTINUE; }
    });
  }catch(IOException e){ throw new IllegalArgumentException("rmtree walk failed: "+e); }
  long bytes=0; int deleted=0; String firstErr=null;
  // 先删文件，再按深度优先顺序删目录（postVisit 收集顺序即子目录在前、父目录在后）
  for(Path f:files){ try{ bytes+=Files.size(f); Files.deleteIfExists(f); deleted++; }catch(IOException e){ if(firstErr==null) firstErr=e.getMessage(); } }
  for(Path d:dirs){ try{ Files.deleteIfExists(d); deleted++; }catch(IOException e){ if(firstErr==null) firstErr=e.getMessage(); } }
  if(firstErr!=null) throw new IllegalArgumentException("rmtree 部分失败: "+firstErr+"（已删 "+deleted+" 个条目, 释放 "+humanSize(bytes)+"）");
  return javaOk("os.file.rmtree","==== 已递归删除目录: "+path+" ====\n删除条目数: "+deleted+"\n释放空间: "+humanSize(bytes)+" ("+bytes+" 字节)",start);
}
/** 新建/写入文件：支持 overwrite 覆盖与 append 追加；仅允许可写白名单目录（/tmp、/opt/os-agent、/home、/root、项目工作目录、配置白名单、动态白名单）；.sh 结尾自动赋予执行权限 */
/**
 * 复制文件（os.file.copy）。
 *
 * 原先没有这个工具，大模型只能用 os.file.write 模拟"复制"，但 write 需要 content，
 * 而参数解析拿不到源文件内容 → content 为空 → 复制失败。配合"复制后删除源文件"的计划，
 * 就出现过源文件被删、副本没建出来的数据丢失。
 *
 * 这里一步完成 读源 → 写目标 → 回读校验：任一环节失败就不产生半成品，
 * 后续的删除步骤也会因本步骤失败而被跳过。
 */
private ToolCallResponse copyJava(Map<String,Object> a,boolean canWrite,long start){
  String rawSrc=String.valueOf(firstNonBlank(a.get("src"),a.get("source"),a.get("from"),a.get("path")));
  String rawDst=String.valueOf(firstNonBlank(a.get("dst"),a.get("dest"),a.get("destination"),a.get("to"),a.get("target"),a.get("newPath")));
  if(rawSrc.isBlank()) throw new IllegalArgumentException("src required: 源文件绝对路径");
  if(rawDst.isBlank()) throw new IllegalArgumentException("dst required: 目标文件绝对路径");
  String src=safeGenericPath(rawSrc,false);
  String dst=safeWritablePath(rawDst);
  boolean overwrite=Boolean.TRUE.equals(a.get("overwrite"));
  if(src.equals(dst)) throw new IllegalArgumentException("src 与 dst 相同: "+src);
  if(Boolean.TRUE.equals(a.get("dryRun")))
    return javaDry("os.file.copy","Java copy: "+src+" -> "+dst+(overwrite?" (overwrite)":""),start);
  if(!canWrite) return dryBlockedResponse("os.file.copy",start);

  Path from=firstExisting(src);
  if(!Files.exists(from)) throw new IllegalArgumentException("source not found: "+src+PATH_HINT);
  if(Files.isDirectory(from)) throw new IllegalArgumentException("source is a directory（复制目录不在本工具范围）: "+src);
  Path to=realPath(dst);
  if(Files.exists(to)&&!overwrite)
    throw new IllegalArgumentException("target already exists: "+dst+"（如需覆盖请显式传 overwrite=true）");
  long size;
  try{
    size=Files.size(from);
    if(size>64L*1024*1024) throw new IllegalArgumentException("source too large for copy: "+humanSize(size));
    if(to.getParent()!=null) Files.createDirectories(to.getParent());
    byte[] data=Files.readAllBytes(from);
    Files.write(to,data);
    // 回读校验：只有字节数与摘要都一致才算成功，避免"看起来成功其实写坏了"
    byte[] back=Files.readAllBytes(to);
    if(back.length!=data.length||!java.util.Arrays.equals(back,data))
      throw new IllegalArgumentException("copy verification failed: 目标文件内容与源文件不一致");
  }catch(IOException e){ throw new IllegalArgumentException("copy failed: "+e); }
  String out="==== 已复制 ====\nsrc="+src+"\ndst="+dst+"\nbytes="+size+"（已回读校验一致）";
  Map<String,Object> meta=new LinkedHashMap<>(normalize("os.file.copy",out));
  meta.put("src",src);
  meta.put("dst",dst);
  meta.put("path",dst);
  meta.put("bytes",size);
  meta.put("contentVerified",true);
  return new ToolCallResponse("SUCCESS",0,limit(out),"",System.currentTimeMillis()-start,meta);
}
/** 新建文件类目标路径的写白名单（与 os.file.write 同一套规则，供 copy 复用） */
private String safeWritablePath(String path){
  String p=path;
  if(p!=null&&p.startsWith("~")) p=System.getProperty("user.home")+p.substring(1);
  String s=logicalPath(p);
  if(s.isBlank()) throw new IllegalArgumentException("path required");
  if(s.equals("/")||s.contains("..")||s.contains("/var/lib/opengauss")||s.contains("pg_wal")
      ||s.startsWith("/proc")||s.startsWith("/sys")||s.startsWith("/dev")) throw new SecurityException("path not allowed: "+path);
  boolean ok=s.startsWith("/tmp")||s.startsWith("/var/tmp")||s.startsWith("/opt/os-agent")||s.startsWith("/home")
      ||s.startsWith("/root")||dynamicWriteOk(s);
  if(!ok){
    try{ safeConfigPath(s,true); }
    catch(RuntimeException ex){ throw new SecurityException("path not allowed: "+path+"（写入仅允许 /tmp、/opt/os-agent、/home、/root、配置白名单或动态白名单）"); }
  }
  return s;
}
private ToolCallResponse writeFileJava(Map<String,Object> a,boolean canWrite,long start){
  String path=String.valueOf(a.getOrDefault("path",""));
  if(path!=null&&path.startsWith("~")) path=System.getProperty("user.home")+path.substring(1);
  String content=String.valueOf(a.getOrDefault("content",""));
  String mode=String.valueOf(a.getOrDefault("mode","overwrite")).trim();
  if(!mode.equals("overwrite")&&!mode.equals("append")) mode="overwrite";
  String s=logicalPath(path);
  if(s.isBlank()) throw new IllegalArgumentException("path required: 必须传文件绝对路径，如 /tmp/test.sh 或 /root/Hello.java");
  if(s.equals("/")||s.contains("..")||s.contains("/var/lib/opengauss")||s.contains("pg_wal")
      ||s.startsWith("/proc")||s.startsWith("/sys")||s.startsWith("/dev")) throw new SecurityException("path not allowed: "+path);
  boolean ok=s.startsWith("/tmp")||s.startsWith("/var/tmp")||s.startsWith("/opt/os-agent")||s.startsWith("/home")
      ||s.startsWith("/root")||s.startsWith("/usr/local/etc/software/os-agent-enterprise")||dynamicWriteOk(s);
  if(!ok){
    // 兜底：配置白名单（如 Maven settings.xml）也允许写入
    try{ safeConfigPath(s,true); }catch(RuntimeException ex){ throw new SecurityException("path not allowed: "+path+"（新建文件仅允许 /tmp、/opt/os-agent、/home、/root、项目工作目录或动态白名单）"); }
  }
  if(content.isBlank() && !"append".equalsIgnoreCase(mode)) throw new IllegalArgumentException("content required");
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.write","Java write: path="+s+" mode="+mode+" bytes="+content.getBytes(StandardCharsets.UTF_8).length,start);
  if(!canWrite) return dryBlockedResponse("os.file.write",start);
  try{
    Path target=realPath(s);
    if(target.getParent()!=null) Files.createDirectories(target.getParent());
    boolean existed=Files.exists(target);
    if("append".equalsIgnoreCase(mode)){
      Files.writeString(target,content,StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.APPEND);
    }else{
      Files.writeString(target,content,StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);
    }
    if(s.endsWith(".sh")){ try{ Files.setPosixFilePermissions(target,PosixFilePermissions.fromString("rwxr-xr-x")); }catch(Exception ignored){} }
    String actual=Files.readString(target,StandardCharsets.UTF_8);
    boolean verified="append".equalsIgnoreCase(mode) ? actual.endsWith(content) : actual.equals(content);
    if(!verified) throw new IOException("post-write content verification failed");
    int utf8Bytes=content.getBytes(StandardCharsets.UTF_8).length;
    Map<String,Object> normalized=new LinkedHashMap<>();
    normalized.put("path",s);
    normalized.put("mode",mode);
    normalized.put("existed",existed);
    normalized.put("contentVerified",true);
    normalized.put("contentCharacters",content.codePointCount(0,content.length()));
    normalized.put("contentUtf8Bytes",utf8Bytes);
    normalized.put("verification","append".equalsIgnoreCase(mode)?"written suffix equals requested content":"file content exactly equals requested content");
    String out="==== 已写入并校验: "+s+" (mode="+mode+", "+(existed?"覆盖":"新建")+"文件, 字符="+normalized.get("contentCharacters")+", UTF-8字节="+utf8Bytes+", contentVerified=true) ====";
    return new ToolCallResponse("SUCCESS",0,out,"",System.currentTimeMillis()-start,normalized);
  }catch(IOException e){ throw new IllegalArgumentException("write failed: "+e); }
}
/** 多文件结构化编辑：行号锚定(fromLine/toLine+expected 校验) 或 文本锚定(oldText/newText 强制唯一)。
 *  批量原子化：所有编辑先在内存应用并逐文件校验，全部成功后才统一写盘；写盘前为每个文件生成备份，任一写失败自动从备份恢复。
 *  相比 os.config.replace 纯字符串匹配，行号锚定从机制上规避"匹配失败/改错位置/半截应用"等历史故障；支持一次提交多个文件。 */
private ToolCallResponse editJava(Map<String,Object> a,boolean canWrite,long start){
  Object filesObj=a.get("files");
  if(!(filesObj instanceof List<?>)) throw new IllegalArgumentException("files required: 传 [{path,edits:[...]},...] 数组（支持多文件一次提交）");
  List<?> files=(List<?>)filesObj;
  if(files.isEmpty()) throw new IllegalArgumentException("files empty");
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.file.edit","Java edit: "+files.size()+" file(s)",start);
  if(!canWrite) return dryBlockedResponse("os.file.edit",start);

  // 1) 参数/路径全量校验 + 读取全部文件到内存（此阶段不落盘）
  List<FileEditJob> jobs=new ArrayList<>();
  for(Object fo:files){
    if(!(fo instanceof Map<?,?> fm)) throw new IllegalArgumentException("files[i] 必须是对象 {path,edits}");
    String path=safeEditPath(fm.get("path")==null?"":String.valueOf(fm.get("path")));
    Object editsObj=fm.get("edits");
    if(!(editsObj instanceof List<?>)) throw new IllegalArgumentException("edits required for "+path);
    List<?> edits=(List<?>)editsObj;
    if(edits.isEmpty()) throw new IllegalArgumentException("edits empty for "+path);
    Path target=firstExisting(path);
    if(!Files.exists(target)) throw new IllegalArgumentException("file not found: "+path);
    String cur;
    try{ cur=Files.readString(target,StandardCharsets.UTF_8); }catch(IOException e){ throw new IllegalArgumentException("read failed: "+path); }
    jobs.add(new FileEditJob(path,target,cur,edits));
  }

  // 2) 内存中逐文件逐编辑应用；任一失败即整体中止（文件未动，天然回滚）
  StringBuilder log=new StringBuilder();
  for(FileEditJob j:jobs){
    String cur=j.content;
    for(Object eo:j.edits){
      if(!(eo instanceof Map<?,?> em)) throw new IllegalArgumentException("edits[i] 必须是对象");
      cur=applySingleEdit(cur,em,j.path);
    }
    String validationErr=validationError(j.path,cur);
    if(validationErr!=null) throw new IllegalArgumentException("edit refused: "+validationErr+" for "+j.path);
    j.newContent=cur;
    log.append("文件: ").append(j.path).append("（").append(j.edits.size()).append(" 个编辑）\n");
  }

  // 3) 全部校验通过后才写盘：先备份全部，再写入全部；任一写失败 → 从备份恢复已写文件
  for(FileEditJob j:jobs){
    Path bak=j.target.resolveSibling(j.target.getFileName().toString()+".osagent.bak."+System.currentTimeMillis());
    try{ Files.writeString(bak,j.content,StandardCharsets.UTF_8); }catch(IOException e){ throw new IllegalArgumentException("backup failed for "+j.path+": "+e); }
    j.bak=bak;
  }
  List<FileEditJob> written=new ArrayList<>();
  try{
    for(FileEditJob j:jobs){
      Files.writeString(j.target,j.newContent,StandardCharsets.UTF_8);
      written.add(j);
    }
  }catch(IOException e){
    for(FileEditJob j:written){ try{ Files.copy(j.bak,j.target,StandardCopyOption.REPLACE_EXISTING); }catch(IOException ignored){} }
    throw new IllegalArgumentException("写盘失败，已自动回滚已写入文件: "+e.getMessage());
  }
  return javaOk("os.file.edit","==== os.file.edit 完成（批量原子提交） ====\n"+log+"备份已保留于 *.osagent.bak.*，可用 os.config.restore 回滚",start);
}

/** 单个编辑应用：行号锚定或文本锚定 */
private String applySingleEdit(String cur,Map<?,?> em,String path){
  // 行号锚定（推荐，规避匹配问题）：fromLine/toLine 1-based 含端点，可选 expected 校验行号处实际内容
  if(em.containsKey("fromLine")){
    int fromLine=toInt(em.get("fromLine"),1,Integer.MAX_VALUE);
    int toLine=em.containsKey("toLine")?toInt(em.get("toLine"),1,Integer.MAX_VALUE):fromLine;
    if(toLine<fromLine) throw new IllegalArgumentException("toLine<fromLine for "+path);
    String[] lines=cur.split("\n",-1);
    if(fromLine>lines.length||toLine>lines.length) throw new IllegalArgumentException("行号越界: "+fromLine+".."+toLine+"（文件共 "+lines.length+" 行）for "+path);
    if(em.containsKey("expected")){
      String[] exp=String.valueOf(em.get("expected")).split("\n",-1);
      if(exp.length!=(toLine-fromLine+1)) throw new IllegalArgumentException("expected 行数("+exp.length+")与行区间("+(toLine-fromLine+1)+"行)不符 for "+path);
      for(int i=0;i<exp.length;i++){
        String actual=lines[fromLine-1+i].trim();
        if(!actual.equals(exp[i].trim()))
          throw new IllegalArgumentException("行号锚定校验失败: 第"+(fromLine+i)+"行实际内容与 expected 不符 for "+path
            +"\n  实际: ["+actual+"]\n  期望: ["+exp[i].trim()+"]\n请用 os.file.read(numbered=true) 重新确认行号");
      }
    }
    String newText=em.get("newText")==null?"":String.valueOf(em.get("newText"));
    if(containsPlaceholderLike(newText)) throw new IllegalArgumentException("newText 疑似占位符/省略写法: "+abbrev(newText,80)+" for "+path);
    StringBuilder sb=new StringBuilder();
    for(int i=0;i<fromLine-1;i++){ sb.append(lines[i]).append('\n'); }
    sb.append(newText);
    if(!newText.endsWith("\n")) sb.append('\n');
    for(int i=toLine;i<lines.length;i++){ sb.append(lines[i]).append(i<lines.length-1?'\n':""); }
    return sb.toString();
  }
  // 文本锚定：oldText/newText（强制唯一，避免改错位置）
  if(em.containsKey("oldText")){
    String oldText=em.get("oldText")==null?"":String.valueOf(em.get("oldText"));
    if(oldText.isBlank()) throw new IllegalArgumentException("oldText blank for "+path);
    if(containsPlaceholderLike(oldText)) throw new IllegalArgumentException("oldText 疑似占位符/省略写法: "+abbrev(oldText,80)+" for "+path);
    String newText=em.get("newText")==null?"":String.valueOf(em.get("newText"));
    if(containsPlaceholderLike(newText)) throw new IllegalArgumentException("newText 疑似占位符/省略写法: "+abbrev(newText,80)+" for "+path);
    int occ=Math.max(1,toInt(em.get("occurrence")==null?"1":String.valueOf(em.get("occurrence")),1,1000));
    int idx=-1,found=0,from=0;
    while(true){
      int i=cur.indexOf(oldText,from);
      if(i<0) break;
      found++;
      if(found==occ){ idx=i; break; }
      from=i+oldText.length();
    }
    int matchLen=oldText.length();
    String mode="精确";
    if(idx<0 && found==0){
      int[] r=findRelaxedMatchWithLen(cur,oldText);
      if(r!=null){ idx=r[0]; matchLen=r[1]; mode="宽松(忽略行首尾空白)"; }
    }
    if(idx<0){
      if(found>0) throw new IllegalArgumentException("oldText 出现 "+found+" 次但 occurrence="+occ+" 越界 for "+path+"，请显式指定 occurrence 或改用行号锚定");
      throw new IllegalArgumentException("oldText not found（含宽松匹配）for "+path+": "+abbrev(oldText,80)+"\n"+snippetAround(cur,oldText));
    }
    return cur.substring(0,idx)+newText+cur.substring(idx+matchLen);
  }
  throw new IllegalArgumentException("edits[i] 必须含 fromLine（行号锚定）或 oldText（文本锚定）for "+path);
}

private String safeEditPath(String path){
  if(path.startsWith("~")) path=System.getProperty("user.home")+path.substring(1);
  String s=logicalPath(path);
  if(s.isBlank()) throw new IllegalArgumentException("path required: 必须传文件绝对路径");
  if(s.equals("/")||s.contains("..")||s.contains("/var/lib/opengauss")||s.contains("pg_wal")
      ||s.startsWith("/proc")||s.startsWith("/sys")||s.startsWith("/dev")) throw new SecurityException("path not allowed: "+path);
  boolean ok=s.startsWith("/tmp")||s.startsWith("/var/tmp")||s.startsWith("/opt/os-agent")||s.startsWith("/home")
      ||s.startsWith("/root")||s.startsWith("/usr/local/etc/software/os-agent-enterprise")||dynamicWriteOk(s);
  if(!ok){
    try{ safeConfigPath(s,true); }catch(RuntimeException ex){ throw new SecurityException("path not allowed: "+path+"（编辑仅允许 /tmp、/opt/os-agent、/home、/root、项目工作目录、配置白名单或动态白名单）"); }
  }
  return s;
}

/** 占位符/省略写法识别：LLM 曾把"实际读取到的...完整行"等描述当 oldText/newText 传入，必然失败，直接拦截 */
private boolean containsPlaceholderLike(String s){
  if(s==null) return false;
  String lower=s.toLowerCase(Locale.ROOT);
  return s.contains("占位符")||s.contains("placeholder")||s.contains("需要根据")||s.contains("先用")
      ||s.contains("待补充")||s.contains("此处用")||s.contains("待定")||s.contains("待确认")||s.contains("稍后")
      ||s.contains("尚未确定")||s.contains("未确定")||s.contains("后续填写")
      ||s.contains("${")||s.contains("xxx")||s.contains("...")||s.contains(">...<")
      ||lower.contains("todo")||lower.contains("tbd")||lower.contains("to be determined")
      ||lower.contains("to be confirmed")||lower.contains("later");
}

private String abbrev(String s,int max){
  if(s==null) return "";
  return s.length()<=max ? s : s.substring(0,max)+"...";
}

private static class FileEditJob{
  final String path; final Path target; final String content; final List<?> edits;
  String newContent; Path bak;
  FileEditJob(String p,Path t,String c,List<?> es){ path=p; target=t; content=c; edits=es; }
}

/** 日志查询：优先读取 /var/log 下常见日志文件末尾；QEMU 下不依赖 journalctl */
private ToolCallResponse journalJava(Map<String,Object> a,long start){
  int limit=toInt(a.getOrDefault("limit",100),1,500);
  String unit=String.valueOf(a.getOrDefault("unit","")).trim();
  List<String> files=List.of("/var/log/syslog","/var/log/messages","/var/log/daemon.log");
  List<String> out=new ArrayList<>();
  for(String f:files){
    Path p=realPath(f);
    if(!Files.exists(p)) continue;
    List<String> tail=tailFile(p,limit);
    if(unit.isBlank()){
      if(!tail.isEmpty()){
        out.add("==== "+f+" ====");
        out.addAll(tail);
      }
    }else{
      List<String> filtered=new ArrayList<>();
      for(String s:tail) if(s.contains(unit)) filtered.add(s);
      if(!filtered.isEmpty()){
        out.add("==== "+f+" ====");
        out.addAll(filtered);
      }
    }
  }
  if(out.isEmpty()&&!isQemuView()&&Files.isExecutable(Path.of("/usr/bin/journalctl"))){
    List<String> cmd=new ArrayList<>(List.of("/usr/bin/journalctl","--no-pager","-n",String.valueOf(limit),"-o","short-iso"));
    if(!unit.isBlank()){
      if(!unit.matches("[A-Za-z0-9@_.-]+")) throw new SecurityException("bad unit name: "+unit);
      cmd.add("-u");
      cmd.add(unit);
    }
    String since=String.valueOf(a.getOrDefault("since","")).trim();
    String until=String.valueOf(a.getOrDefault("until","")).trim();
    if(!since.isBlank()){
      cmd.add("--since");
      cmd.add(since);
    }
    if(!until.isBlank()){
      cmd.add("--until");
      cmd.add(until);
    }
    ToolCallResponse journal=runProcess(cmd,"os.log.journal_query",start);
    if("SUCCESS".equals(journal.status())&&!journal.stdout().isBlank()&&!journal.stdout().contains("No journal files were opened")) return journal;
    if(!"SUCCESS".equals(journal.status())) return journal;
  }
  if(out.isEmpty()) out.add("(no readable log entries; grant systemd-journal access or configure a readable log file)");
  return javaOk("os.log.journal_query",String.join("\n",out),start);
}
private List<String> tailFile(Path p,int n){
  ArrayDeque<String> q=new ArrayDeque<>();
  try(BufferedReader r=Files.newBufferedReader(p,StandardCharsets.UTF_8)){
    String line;
    while((line=r.readLine())!=null){
      q.addLast(line);
      if(q.size()>n) q.removeFirst();
    }
  }catch(Exception ignored){}
  return new ArrayList<>(q);
}
private ToolCallResponse serviceStatusJava(Map<String,Object> a,long start){
  String name=unitBase(allowedUnit(String.valueOf(a.getOrDefault("serviceName","nginx"))));
  if(Boolean.TRUE.equals(a.get("dryRun"))) return javaDry("os.service.status","Java status: service="+name,start);
  Path unit=null;
  for(String d:List.of("/etc/systemd/system","/usr/lib/systemd/system","/lib/systemd/system")){
    Path p=realPath(d).resolve(name+".service");
    if(Files.exists(p)){ unit=p; break; }
  }
  // 无 systemd unit（如 QEMU 模拟 loongarch 环境无 host 包管理器/unit）：改用 pid 文件 + 进程 cmdline + 端口探测
  if(unit==null){
    boolean active=pidFileAlive(name)||processCmdlineContains(name);
    String out=String.format("service=%s%nunit=not-found（无 systemd unit，已用 pid 文件+进程探测）%nactive=%s",name,active?"active":"inactive");
    return javaOk("os.service.status",out,start);
  }
  String execStart="";
  try{
    for(String line:Files.readAllLines(unit,StandardCharsets.UTF_8)){
      String t=line.trim();
      if(t.startsWith("ExecStart=")) execStart=t.substring("ExecStart=".length());
    }
  }catch(IOException e){ throw new IllegalArgumentException("unit read failed: "+e); }
  boolean active=Files.exists(realPath("/run/systemd/units").resolve(name+".service"))||processMatches(execStart,name);
  String out=String.format("service=%s%nunit=%s%nexecStart=%s%nactive=%s",name,unit,execStart,active?"active":"inactive");
  return javaOk("os.service.status",out,start);
}
/** 探测 pid 文件对应的进程是否存活：/run/<name>.pid、/var/run/<name>.pid */
private boolean pidFileAlive(String name){
  for(String d:List.of("/run","/var/run")){
    Path pf=realPath(d).resolve(name+".pid");
    if(!Files.exists(pf)) continue;
    try{
      String pid=Files.readString(pf,StandardCharsets.UTF_8).trim().split("\\s+")[0];
      if(pid.matches("\\d+")&&Files.exists(realPath("/proc").resolve(pid))) return true;
    }catch(Exception ignored){}
  }
  return false;
}
/** 按服务名子串匹配 proc 目录下进程的 cmdline（QEMU 场景 cmdline 形如 .../qemu-loongarch64 -L ... /usr/sbin/nginx） */
private boolean processCmdlineContains(String name){
  try(var ds=Files.newDirectoryStream(procRoot())){
    for(Path d:ds){
      String pid=d.getFileName().toString();
      if(!pid.chars().allMatch(Character::isDigit)) continue;
      String cmd=readCmdline(pid,"");
      if(!cmd.isBlank()&&cmd.contains(name)) return true;
    }
  }catch(Exception ignored){}
  return false;
}
private boolean processMatches(String execStart,String name){
  String key=execStart.isBlank()?name:execStart.split("\\s+")[0];
  try(var ds=Files.newDirectoryStream(procRoot())){
    for(Path d:ds){
      String pid=d.getFileName().toString();
      if(!pid.chars().allMatch(Character::isDigit)) continue;
      String cmd=readCmdline(pid,"");
      if(!cmd.isBlank()&&cmd.contains(key)) return true;
    }
  }catch(Exception ignored){}
  return false;
}
private List<String> service(String action,Map<String,Object> a){ String unit=allowedUnit(String.valueOf(a.getOrDefault("serviceName","nginx"))); return List.of("/usr/bin/sudo","-n","/usr/bin/systemctl",action,unit); }
 private String safePath(String p,boolean write){ try{ Path real=Path.of(p).normalize().toAbsolutePath(); String s=real.toString(); if(s.contains("..")||s.contains("/var/lib/opengauss")||s.contains("pg_wal")) throw new SecurityException("path not allowed: "+p); boolean ok=ALLOWED_ROOTS.stream().map(this::canonicalPath).anyMatch(canonicalPath(s)::startsWith)||(write?dynamicWriteOk(s):dynamicReadOk(s)); if(!ok) throw new SecurityException("path not allowed: "+p+PATH_HINT); return s; }catch(RuntimeException e){throw e;}catch(Exception e){throw new SecurityException("bad path");} }
private int toInt(Object o,int min,int max){ int v=Integer.parseInt(String.valueOf(o)); if(v<min||v>max) throw new IllegalArgumentException("out of range"); return v; }
private String firstNonBlank(Object... values){
  for(Object v: values){
    String s=v==null?"":String.valueOf(v).trim();
    if(!s.isBlank()) return s;
  }
  return "";
}
private String limit(String s){ return s==null?"":(s.length()>65536?s.substring(0,65536):s); }
 /**
  * Every discovery tool returns machine-readable facts in addition to stdout.
  * Backend data-flow binding must consume these fields instead of guessing from
  * human-oriented command output.
  */
 Map<String,Object> normalize(String tool,String out){
   Map<String,Object> normalized=new LinkedHashMap<>();
   normalized.put("tool",tool);
   normalized.put("sample",limit(out));
   normalized.put("collectedAt",java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).toString());
   try{
     switch(tool){
       case "os.file.locate" -> {
         List<Map<String,Object>> paths=new ArrayList<>();
         for(String line:out.lines().toList()){
           if(line.isBlank()||line.startsWith("(")) continue;
           String[] f=line.split("\\t",3);
           if(f.length<3||!f[2].startsWith("/")) continue;
           Map<String,Object> fact=new LinkedHashMap<>();
           fact.put("path",f[2]);
           try{ fact.put("size",Long.parseLong(f[0])); }catch(Exception ignored){}
           fact.put("modifiedAt",f[1]);
           paths.add(fact);
         }
         normalized.put("paths",paths);
         normalized.put("count",paths.size());
         normalized.put("unique",paths.size()==1);
       }
       case "os.disk.find_large_files" -> {
         List<Map<String,Object>> files=new ArrayList<>();
         for(String line:out.lines().toList()){
           if(line.isBlank()||line.startsWith("(")) continue;
           String[] f=line.split("\\t",2);
           if(f.length<2||!f[1].startsWith("/")) continue;
           Map<String,Object> fact=new LinkedHashMap<>();
           fact.put("path",f[1]);
           fact.put("parentPath",Path.of(f[1]).getParent().toString());
           try{ fact.put("size",Long.parseLong(f[0])); }catch(Exception ignored){}
           files.add(fact);
         }
         // Domain-specific view plus the stable discovery contract consumed by Backend.
         normalized.put("files",files);
         normalized.put("paths",files);
         normalized.put("count",files.size());
         normalized.put("unique",files.size()==1);
       }
       case "os.file.info" -> {
         Map<String,Object> fact=parseKeyValues(out);
         coerceLong(fact,"size");
         coerceBoolean(fact,"isDirectory");
         coerceBoolean(fact,"isRegularFile");
         normalized.put("file",fact);
         if(fact.get("path")!=null) normalized.put("paths",List.of(fact));
       }
       case "os.bin.which" -> {
         List<Map<String,Object>> paths=new ArrayList<>();
         for(String line:out.lines().toList()){
           String p=line.trim(); int note=p.indexOf('（'); if(note>0) p=p.substring(0,note).trim();
           if(p.startsWith("/")) paths.add(Map.of("path",p));
         }
         normalized.put("paths",paths);
         normalized.put("count",paths.size());
       }
       case "os.env.get" -> {
         int eq=out.indexOf('=');
         if(eq>0){
           String name=out.substring(0,eq).trim(), value=out.substring(eq+1).trim();
           normalized.put("name",name); normalized.put("value",value);
           normalized.put("variables",Map.of(name,value));
           if(value.startsWith("/")) normalized.put("paths",List.of(Map.of("path",value)));
         }
       }
       case "os.service.status" -> {
         Map<String,Object> service=parseKeyValues(out);
         if(service.get("service")!=null) service.put("name",service.get("service"));
         normalized.put("services",service.isEmpty()?List.of():List.of(service));
       }
       case "os.process.list","os.process.zombie_scan" -> {
         List<Map<String,Object>> processes=new ArrayList<>();
         for(String line:out.lines().toList()){
           String[] f=line.trim().split("\\s+",7);
           if(f.length<7||!f[0].matches("\\d+")) continue;
           Map<String,Object> process=new LinkedHashMap<>();
           process.put("pid",Integer.parseInt(f[0])); process.put("ppid",Integer.parseInt(f[1]));
           process.put("user",f[2]); process.put("state",f[3]);
           process.put("cpu",Double.parseDouble(f[4])); process.put("memory",Double.parseDouble(f[5]));
           process.put("command",f[6]); processes.add(process);
         }
         normalized.put("processes",processes); normalized.put("count",processes.size());
       }
       case "os.net.ports" -> {
         List<Map<String,Object>> listeners=new ArrayList<>();
         java.util.regex.Pattern p=java.util.regex.Pattern.compile("^(\\S+)\\s+(\\S+)\\s+uid=(\\S+)\\s+pid=(\\S+)\\s+cmd=(.*?)\\s+inode=(\\S+)$");
         for(String line:out.lines().toList()){
           java.util.regex.Matcher m=p.matcher(line.trim()); if(!m.matches()) continue;
           String endpoint=m.group(2); int colon=endpoint.lastIndexOf(':'); if(colon<0) continue;
           Map<String,Object> listener=new LinkedHashMap<>();
           listener.put("protocol",m.group(1)); listener.put("address",endpoint.substring(0,colon));
           listener.put("port",Integer.parseInt(endpoint.substring(colon+1)));
           listener.put("uid",m.group(3));
           if(m.group(4).matches("\\d+")) listener.put("pid",Integer.parseInt(m.group(4)));
           listener.put("command",m.group(5)); listener.put("inode",m.group(6)); listeners.add(listener);
         }
         normalized.put("listeners",listeners); normalized.put("count",listeners.size());
       }
       default -> {}
     }
   }catch(Exception e){ normalized.put("normalizationWarning",e.getMessage()); }
   return normalized;
 }
 private Map<String,Object> parseKeyValues(String text){
   Map<String,Object> out=new LinkedHashMap<>();
   for(String line:text.lines().toList()){
     int eq=line.indexOf('='); if(eq<=0) continue;
     out.put(line.substring(0,eq).trim(),line.substring(eq+1).trim());
   }
   return out;
 }
 private void coerceLong(Map<String,Object> map,String key){
   Object v=map.get(key); if(v==null) return;
   try{ map.put(key,Long.parseLong(String.valueOf(v))); }catch(Exception ignored){}
 }
 private void coerceBoolean(Map<String,Object> map,String key){
   Object v=map.get(key); if(v!=null) map.put(key,Boolean.parseBoolean(String.valueOf(v)));
 }
}
