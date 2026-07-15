package com.osagent.backend.db;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.*;

@Component
public class Db {
    private final JdbcTemplate jdbc;
    public Db(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public JdbcTemplate jdbc() { return jdbc; }
    public List<Map<String,Object>> list(String sql, Object... args) { return jdbc.queryForList(sql, args); }
    public Map<String,Object> one(String sql, Object... args) { List<Map<String,Object>> rows = list(sql, args); if(rows.isEmpty()) throw new NoSuchElementException("record not found"); return rows.get(0); }
    public Optional<Map<String,Object>> opt(String sql, Object... args) { List<Map<String,Object>> rows = list(sql, args); return rows.isEmpty()?Optional.empty():Optional.of(rows.get(0)); }
    public long insert(String sql, Object... args) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> { PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS); for(int i=0;i<args.length;i++) ps.setObject(i+1,args[i]); return ps; }, kh);
        Number n = kh.getKey(); return n==null?0:n.longValue();
    }
    public int update(String sql, Object... args) { return jdbc.update(sql, args); }
    public int delete(String sql, Object... args) { return jdbc.update(sql, args); }
}
