package com.osagent.backend.common;
import java.util.List;
public record PagedResponse<T>(List<T> records, long total, int pageNo, int pageSize) {}
