# Git collaboration

Work from a checkout of the canonical repository and create a branch for Mac or Windows changes. The Windows workspace ZIP is a source snapshot without Git history. To recover work from it, copy the intended source changes into a fresh clone and review the resulting diff. Run native Windows checks from a Windows checkout and record whether the machine used native x64 or ARM emulation.

Use your own GitHub authentication on each machine. Keep developer credentials, local configuration, household records, exports, backups and generated packages outside Git. Store local Compose settings in the ignored `.env` and application credentials in the protected locations described in the [README](../README.md).

## Check before pushing

Install Gitleaks and stage the specific source files you want to share. Review the filenames and the staged diff. Scan both the staged changes and the existing history using the repository's [Gitleaks rules](../.gitleaks.toml).

```sh
git diff --cached --name-status
gitleaks git --staged --redact .
gitleaks git --log-opts='--all --reflog' --redact .
```

## Prepare a public source snapshot

1. Audit from a fresh clone of the private GitHub repository. Inventory every branch and tag, including branches outside the default branch. Check GitHub issues, pull requests, releases, Actions artifacts, and forks for any files or private content outside the Git tree.
2. Scan all reachable history with Gitleaks. Review file paths and deleted files across commits for credentials, data exports, backups, images, and binaries. Check commit author and committer identities for personal email addresses. Compare against known local credential values in a local, redacted scan. Review any installer or archive separately.
3. If you find an exposed credential, revoke or rotate it with the provider. Keep private household data out of the source tree, repository metadata, and artifacts. [GitHub guidance on sensitive data](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/removing-sensitive-data-from-a-repository)
4. Export the reviewed source files into a separate directory and initialize a new Git repository. Remove private notes and generated files, add the chosen license, and scan the exact resulting tree. Create one initial commit with the public author identity. Verify the commit has no parents and that only the intended branch exists.
5. Push only that branch to a new GitHub repository. Check its commit count, refs, and artifacts before making it public. Keep the existing repository private to retain the development history. Enable GitHub secret scanning and push protection where available. [GitHub visibility changes](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/managing-repository-settings/setting-repository-visibility)
