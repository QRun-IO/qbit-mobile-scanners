# Mobile record UX improvements

User direction: Add photo belongs in the record's Actions menu, alongside other actions. Address the full TC22 visual review in the existing app and maintained demo.

1. Preserve table page, scroll, search and filter state across record navigation and recreation.
2. Keep record identity visible; add Details, related-record and Photos navigation, collapsible field groups, compact summaries and formatted values.
3. Put capture/selection behind Actions → Add photo; retain pending-upload guards. Browse saved attachments with lifecycle status and authorized previews.
4. Use standard semantic metadata, query/count/process and owner attachment/download APIs. Preserve existing permissions and quarantine.
5. Verify unit/build/lint, isolated real native flows, and actual TC22 layout; update the same app/server with preserved data.

No source publication is included in this request.

## Progress

Implementation is complete. Android unit/lint/build checks and the composed server checks pass; the existing process-photo native regression passes. Final native acceptance for search/filter/back restoration, related tabs, Actions → Add photo and approved/quarantined photo presentation is running. Updating the maintained server and existing TC22 app, followed by an actual-device visual pass, remains pending.
