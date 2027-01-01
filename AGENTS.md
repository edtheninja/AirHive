<!-- LOVABLE:BEGIN -->
> [!IMPORTANT]
> This project is connected to [Lovable](https://lovable.dev). Avoid rewriting
> published git history — force pushing, or rebasing/amending/squashing commits
> that are already pushed — as it rewrites history on Lovable's side and the
> user will likely lose their project history.
>
> Commits you push to the connected branch sync back to Lovable and show up in
> the editor, so keep the branch in a working state.
<!-- LOVABLE:END -->

## AirHive contribution workflow

Use small, domain-based atomic commits in dependency order. Follow Conventional
Commits with a type and a scope matching the actual responsibility, for example
`feat(recovery): verify the encrypted archive before apply`. Prefer established
domains such as auth, database, recovery, maintenance, provisioning, scheduling,
fleet, bookings, frontend, testing, infrastructure, deployment and docs.

- Keep each commit buildable and pair implementation with directly coupled tests.
  Split unrelated hunks even when they share a file. Avoid artificial commits.
- Preserve existing work. Stage only reviewed paths or hunks. Never use
  `git add .` or stage secrets, environment files, generated builds, database
  dumps or temporary audit reports.
- Before each commit inspect `git diff --cached --name-status` and the full
  `git diff --cached`, run `git diff --cached --check` and verify scope, safety
  and relevant tests. Never bypass hooks or rewrite published history.
- Check final status, history and the cumulative diff against the starting
  revision. Report outstanding changes and verification gaps separately.
  Obtain authorization for remote publication, merging and deployment.
