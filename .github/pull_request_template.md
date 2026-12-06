## Summary

<!-- What changed and why. Link the issue with `Closes #NNN`. -->

## Test plan

- [ ] `mvn -f aegisguard-modern/pom.xml verify` passes locally
- [ ] Behavioral regression test added for every bug fix (named after the issue, e.g. `issueNNNShortName`)
- [ ] No new `*ContractTest` source-greps for behavior (source greps are for resource/config linting only)
- [ ] Language packs kept in parity for any new `sendKey`/`tr` keys
- [ ] Folia-safe: no new direct `Bukkit.getScheduler()` calls — dispatch through `AegisScheduler`
