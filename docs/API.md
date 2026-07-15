# API 总表

统一前缀：`/api/v1`。统一响应：`{code,message,data,traceId}`。

## 认证与权限

- POST `/auth/login`
- GET `/users`
- POST `/users`

## Dashboard / 通知 / 节点

- GET `/dashboard/summary`
- GET `/notifications`
- GET `/nodes`
- POST `/nodes/{id}/test`
- GET `/nodes/{id}/metrics`

## Agent

- POST `/agent/sessions`
- GET `/agent/sessions/{id}/messages`
- POST `/agent/messages`
- GET `/agent/runs`
- GET `/agent/runs/{id}`
- GET `/agent/runs/{id}/events`
- GET `/agent/runs/{id}/timeline`
- POST `/agent/runs/{id}/cancel`
- POST `/agent/runs/{id}/retry`
- GET `/agent/runs/{id}/report`

## Tools / Safety / Approval

- GET `/tools`
- POST `/tools/dry-run`
- GET `/tools/invocations`
- GET `/safety/policies`
- POST `/safety/policies/test`
- GET `/safety/decisions`
- GET `/approvals`
- POST `/approvals/{id}/approve`
- POST `/approvals/{id}/reject`

## 审计 / 知识库 / 设置

- GET `/audit/logs`
- GET `/audit/export`
- GET `/knowledge/docs`
- POST `/knowledge/docs`
- GET `/knowledge/search`
- GET `/settings`
- PUT `/settings`
- POST `/system/backup`
- POST `/system/restore`
