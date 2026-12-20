package com.group.oa;

public record Task(String id, String kind, String title, String applicant, String deptName,
                   String summary, String createdAt, String status, boolean canDecide,
                   boolean canWithdraw, String progress, boolean own) {}
