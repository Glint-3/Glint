# How This GitHub Is Organised

A short map of this project's pages, in plain words.

## The Two Branches

| Branch | What It Holds | When It Changes |
|---|---|---|
| **Main** | The clean released app | Only at a release |
| **Test** | The work being tested | When new work is pushed |

There are no other branches. Tests never create branches and never write to the project.

## The Four Workflows (The Actions Page)

They are numbered so they always appear in the same order.

A release is not made on GitHub: it is built and signed on the owner's computer (`python scripts/release.py`), so the signing key never leaves it. GitHub only shows the finished release.

| Name | When It Runs | What It Does | How Long |
|---|---|---|---|
| **1 Check** | After every push | Looks for anything private, checks every screen works with the remote, runs the unit tests | About 5 minutes |
| **2 Test Build** | After every push to Test | Builds the test app, to prove it still builds | About 5 minutes |
| **3 Night Tests** | Once a night, only if Test changed that day | Walks the app on pretend TVs: screens, speed, a small TV with little memory, a pretend tablet with taps and swipes, and a long run of hours | 4 to 5 hours |

## Where To Look

| I Want To Know | Look Here |
|---|---|
| What the project is | The front page (README) |
| The latest version and what changed | **Releases**, or [CHANGELOG.md](CHANGELOG.md) |
| Whether the last change is fine | **Actions**, the newest "1 Check" run: green means fine |
| What last night's tests found | **Actions**, the newest "3 Night Tests" run, its Summary |
| Pictures from the tests | The same run, under Artifacts, the files ending in "Pictures" |

## Reading A Run

Open a run and read its **Summary**: it says in plain words what passed and what did not. A green tick means everything passed; a red cross means something needs fixing before the next release.

## The Folders

| Folder | What Is In It |
|---|---|
| `app` | The app itself |
| `scripts`, `qa` | The checks and the pretend-TV tests, with their made-up playlist |
| `Docs` | Working notes: the design guide, the test list, the data rules |
| `licenses` | Credits and licence texts |

## The Rules We Keep

- Nothing private is ever in the project: no playlist addresses, logins, keys or signing files.
- The pretend TVs use a made-up playlist: no real film, channel or provider.
- A release is made only on the owner's word.
- Test builds are for the pretend TVs only. Family TVs get releases only.
