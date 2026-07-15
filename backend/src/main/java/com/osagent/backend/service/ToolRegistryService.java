package com.osagent.backend.service;
import com.osagent.backend.db.Db;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.util.*;
@Service
public class ToolRegistryService {
  private final Db db;

  @Value("${app.safety.allowed-services:nginx,redis,opengauss,os-agent-backend,os-agent-executor,mysql,tomcat,node,grafana}")
  private String allowedServicesConfig;

  @Value("${app.safety.allowed-roots:/var/log,/var/tmp,/tmp,/opt/os-agent,/home}")
  private String allowedRootsConfig;

  public ToolRegistryService(Db db){this.db=db;}
  public List<Map<String,Object>> list(Boolean enabled){ return enabled==null?db.list("select id, name, title, category, risk_level as risk, executor_account as account, approval_policy as approval, enabled as status, call_count as calls, template, timeout, constraints, DATE_FORMAT(updated_at, '%Y-%m-%d %H:%i') as updated from tools order by category,name"):db.list("select id, name, title, category, risk_level as risk, executor_account as account, approval_policy as approval, enabled as status, call_count as calls, template, timeout, constraints, DATE_FORMAT(updated_at, '%Y-%m-%d %H:%i') as updated from tools where enabled=? order by category,name", enabled); }
  public Map<String,Object> get(String name){ return db.one("select * from tools where name=? and enabled=true order by version desc limit 1", name); }
  public List<String> allowedServices(){ return Arrays.asList(allowedServicesConfig.split(",")); }
  public List<String> allowedRoots(){ return Arrays.asList(allowedRootsConfig.split(",")); }
}
