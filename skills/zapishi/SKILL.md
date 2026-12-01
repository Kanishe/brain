---
name: zapishi
description: Use when the user says «запиши» or «сохрани» — summarize the dialogue and file it as a note in the correct brain area with valid frontmatter and an updated index.
---

# запиши

When the user says «запиши»/«сохрани»:

1. Decide the target domain/area under `/brain` (`work`, `live`, `profile`, …).
   If ambiguous, ask — do not guess.
2. Read the area manifest to get `layout` and `sensitivity`:
   `cat /brain/<area>/.brain.yml`
3. SECRETS AND OUTSIDE WORLD: never write tokens, passwords, keys or cookies into
   a note. Areas are all visible to every agent, so notes may link across areas;
   only content that would leave the vault (public repo, chat, external service)
   needs the user's explicit OK.
4. Write the note following `/opt/brain/conventions/note-format.md`:
   filename `YYYY-MM-DD_topic.md`, full frontmatter including rich `keywords`
   (synonyms + natural phrases the user would later search by).
5. Rebuild the index: `brain index /brain/<area>`
6. Confirm what was written and where.
