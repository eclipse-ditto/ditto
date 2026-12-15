# Security Policy

Eclipse Ditto follows the [Eclipse Vulnerability Reporting Policy](https://www.eclipse.org/security/policy/).  
Vulnerabilities are tracked by the Eclipse security team, in cooperation with the Ditto project leads. 
Fixing vulnerabilities is taken care of by the Ditto project committers, with assistance and guidance of the security team.

## How To Report a Vulnerability

If you think you have found a vulnerability in this repository, please report it to us through coordinated disclosure.

**Please do not report security vulnerabilities through public issues, discussions, or change requests.**

Instead, report it using one of the following ways:

* Create a [confidential issue](https://gitlab.eclipse.org/security/vulnerability-reports/-/work_items/new?issue[confidential]=true) in the Eclipse Foundation Vulnerability Reporting Tracker
* Report a [vulnerability](https://github.com/eclipse-ditto/ditto/security/advisories/new) directly via private vulnerability reporting on GitHub

You can find more information about reporting and disclosure at the [Eclipse Foundation Security page](https://www.eclipse.org/security/).

Please include as much of the information listed below as you can to help us better understand and resolve the issue:

* The type of issue (e.g., buffer overflow, SQL injection, or cross-site scripting)
* Affected version(s)
* Impact of the issue, including how an attacker might exploit the issue
* Step-by-step instructions to reproduce the issue
* The location of the affected source code (tag/branch/commit or direct URL)
* Full paths of source file(s) related to the manifestation of the issue
* Configuration required to reproduce the issue
* Log files that are related to this issue (if possible)
* Proof-of-concept or exploit code (if possible)

This information will help us triage your report more quickly.

## Supported Versions

Eclipse Ditto provides security updates for the two most recent minor versions.  
These versions of Eclipse Ditto are currently being supported with security updates.

| Version | Supported          |
|---------| ------------------ |
| 3.9.x   | :white_check_mark: |
| 3.8.x   | :white_check_mark: |
| < 3.8.0 | :x:                |
