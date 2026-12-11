# root_grant_self

Give Mika its own system permissions on this rooted phone: accessibility (screen reading), notification listener (read notifications), and usage access (which apps are used).

These are the same switches the user would flip in Settings, just done in one step. Only Mika's own components are touched; no other app is affected.

- `accessibility`: screen reading. Needed for UI automation and reading on-screen text.
- `notification`: read notifications. Needed to see messages, codes, and reminders.
- `usageStats`: see which apps are used. Needed to understand what the user is doing.

Grant only what the user asked for. Each one is a real system permission: turning on accessibility or notification access lets Mika see what is on screen and in the notification shade.
