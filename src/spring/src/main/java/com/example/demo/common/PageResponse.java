package com.example.demo.common;

import java.util.List;

/** List response: {"items": [...], "total": n}. */
public record PageResponse<T>(List<T> items, long total) {
}
