package com.osagent.backend.controller;
import com.osagent.backend.common.ApiResponse;import com.osagent.backend.dto.Requests.*;import com.osagent.backend.service.AgentService;import jakarta.validation.Valid;import org.springframework.web.bind.annotation.*;import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;import java.util.*;
@RestController @RequestMapping("/agent")
public class AgentController { private final AgentService agent; public AgentController(AgentService agent){this.agent=agent;}
  @PostMapping("/sessions") public ApiResponse<Map<String,Object>> session(@Valid @RequestBody CreateSessionRequest r){return ApiResponse.ok(agent.createSession(r));}
  @GetMapping("/sessions") public ApiResponse<List<Map<String,Object>>> sessions(){return ApiResponse.ok(agent.sessions());}
  @DeleteMapping("/sessions/{id}") public ApiResponse<Void> deleteSession(@PathVariable Long id){agent.deleteSession(id);return ApiResponse.ok(null);}
  @GetMapping("/sessions/{id}/messages") public ApiResponse<List<Map<String,Object>>> messages(@PathVariable Long id){return ApiResponse.ok(agent.messages(id));}
  @PostMapping("/messages") public ApiResponse<Map<String,Object>> send(@Valid @RequestBody SendMessageRequest r){return ApiResponse.ok(agent.send(r));}
  @PostMapping("/messages/smart") public ApiResponse<Map<String,Object>> sendSmart(@Valid @RequestBody SendMessageRequest r){return ApiResponse.ok(agent.sendSmart(r));}
  @PostMapping("/messages/multi") public ApiResponse<Map<String,Object>> sendMultiAgent(@Valid @RequestBody SendMessageRequest r){return ApiResponse.ok(agent.sendMultiAgent(r));}
  @GetMapping("/runs") public ApiResponse<List<Map<String,Object>>> runs(){return ApiResponse.ok(agent.runs());}
  @GetMapping("/runs/{id}") public ApiResponse<Map<String,Object>> run(@PathVariable Long id){return ApiResponse.ok(agent.run(id));}
  @GetMapping("/runs/{id}/events") public SseEmitter events(@PathVariable Long id){return agent.events(id);}
  @GetMapping("/runs/{id}/timeline") public ApiResponse<List<Map<String,Object>>> timeline(@PathVariable Long id){return ApiResponse.ok(agent.timeline(id));}
  @PostMapping("/runs/{id}/cancel") public ApiResponse<Void> cancel(@PathVariable Long id){agent.cancel(id);return ApiResponse.ok(null);}
  @PostMapping("/runs/{id}/retry") public ApiResponse<Void> retry(@PathVariable Long id){agent.retry(id);return ApiResponse.ok(null);}
  @GetMapping("/runs/{id}/report") public ApiResponse<Map<String,Object>> report(@PathVariable Long id){return ApiResponse.ok(agent.report(id));}
}
