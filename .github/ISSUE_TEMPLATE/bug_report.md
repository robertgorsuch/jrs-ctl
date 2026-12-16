---
name: Bug report
about: A problem with jrsctl. There is no maintenance or support, so nobody is committed to answer, fix or release.
title: ''
labels: ''
assignees: ''

---

**Do not report a security problem here.** Use the private report linked on the issue chooser (see `docs/security.md`).

**What happened**
The command you ran, what you expected, what you got, and the exit code.

**The exact command**
```
jrsctl ...
```

**Versions**
- jrsctl (`jrsctl --version`):
- Operating system and version:
- JasperReports Server version and edition (CE or PRO):
- Install layout (bundled installer, or WAR plus buildomatic) and database:

**Relevant lines of `logs/jrsctl.log`**
Passwords are masked in the log; read it before you paste it. `jrsctl runs support-bundle <run-id>` collects the run's details, the server identity and the log in one zip, but attach it only if you have read it too.

**Run id**
If a run was started, its id (`jrsctl runs list`), and what `jrsctl runs show <run-id>` says.

**Additional context**
Anything else: a proxy, a service manager, antivirus, a network share.
