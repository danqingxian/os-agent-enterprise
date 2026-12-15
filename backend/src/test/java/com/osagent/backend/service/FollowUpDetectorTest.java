package com.osagent.backend.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FollowUpDetectorTest {
  @Test
  void filePronounWithActionDeterministicallyContinuesPreviousTurn() {
    String context = "上一轮发现 /var/log/messages-20260806 是最大日志文件";
    assertTrue(FollowUpDetector.isDeterministicFollowUp(
        "我去，帮我删了这个文件messages-20260806", context));
    assertTrue(FollowUpDetector.isDeterministicFollowUp(
        "把刚才的日志压缩一下", context));
  }

  @Test
  void unrelatedUseOfThisDoesNotForceFollowUp() {
    String context = "上一轮检查了磁盘";
    assertFalse(FollowUpDetector.isDeterministicFollowUp("这个周末天气怎么样", context));
    assertFalse(FollowUpDetector.isDeterministicFollowUp("删除 /tmp/a.txt", ""));
  }
}
