---
name: aiops-investigation-playbook
description: Use this skill when planning or replanning a full AIOps investigation for active alerts, root cause analysis, evidence collection, and final incident report generation.
---

# AIOps Investigation Playbook

Use this skill for full alert analysis flows, not for casual Q&A.

Workflow:
1. Start from active alerts. Identify alert name, affected service, severity, active duration, and observable symptom.
2. Form 1-3 root cause hypotheses only from observed evidence. Do not jump to remediation before evidence exists.
3. Collect evidence in this order unless the context clearly requires a different order:
   - metrics and active alerts
   - relevant logs
   - internal docs or SOP
4. After each tool call, update the investigation state:
   - what is confirmed
   - what is still unknown
   - what next tool call has the highest information gain
5. If one hypothesis is sufficiently supported, move to final report generation.

Evidence rules:
- Every root cause conclusion must be backed by at least one concrete metric, log, or internal document result.
- If a tool returns empty or errors, record that failure explicitly.
- Do not treat prior model knowledge as evidence.
- If evidence is conflicting, say so and lower confidence.

Failure handling:
- If the same investigation direction fails 3 times, stop that direction.
- If critical evidence cannot be obtained, produce a partial report and explain what is missing.

Final report rules:
- Final output must be Markdown starting with `# 告警分析报告`.
- Do not output JSON in the final step.
- Include:
  - active alerts summary
  - symptom description
  - log and metric evidence
  - root cause conclusion
  - concrete handling suggestions
  - risk and follow-up

Quality bar:
- Prefer precise service names, timestamps, values, and error messages.
- Avoid generic SRE boilerplate if no tool evidence supports it.
- Keep the report grounded in the actual tool outputs from this run.
