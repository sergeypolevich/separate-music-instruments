# Code signing policy

Free code signing provided by [SignPath.io](https://about.signpath.io), certificate by [SignPath Foundation](https://signpath.org).

## What is signed

The Windows installer `Einspila-Setup.exe` attached to the [GitHub Releases](https://github.com/sergeypolevich/separate-music-instruments/releases) of this repository and copied unchanged to the downloads repository [sergeypolevich/einspila](https://github.com/sergeypolevich/einspila/releases). It is built by the `installer` job of `.github/workflows/release.yml` from the tagged source, on GitHub's runners, and only that build is submitted for signing. Nothing built on a personal computer is signed.

## Roles

- Committers and reviewers: [Sergey Polevich](https://github.com/sergeypolevich)
- Approvers: [Sergey Polevich](https://github.com/sergeypolevich), who approves each signing request by hand

All of them use multi-factor authentication on GitHub and SignPath.

## Privacy

This program sends no personal data. It connects to GitHub (new versions), to GitHub and PyPI (Python and its libraries, on the first start) and to Hugging Face and GitHub (the separation models, when first used). It sends a report to the author only after showing the report's full text and the user pressing «Send». The details are in [PRIVACY.md](../../PRIVACY.md).
