"""User administration from the command line, for the first sign-in and for recovery.

    python -m app.users create --email owner@example.com --name "Owner" --role admin
    python -m app.users bootstrap --out .demo-login.txt
    python -m app.users demo-user

`create` reads the password from the VIXION_USER_PASSWORD environment variable, or prompts for it (twice).
`demo-user` (demo mode only) creates or refreshes the reviewer named by VIXION_DEMO_LOGIN_EMAIL / _PASSWORD.
`bootstrap` does nothing when any user exists; otherwise it creates an admin with a random password and writes the
credentials to --out (owner-only permissions where the OS supports them). The password is never printed.
"""

import argparse
import getpass
import os
import secrets
import sys
import time
from pathlib import Path

from app.auth import AuthService, UserError
from app.config import Settings
from app.schemas import Role
from app.store import Store

PASSWORD_ENV = "VIXION_USER_PASSWORD"


def _auth() -> AuthService:
    settings = Settings()
    return AuthService(Store(settings.db_path), settings, time.time)


def _password() -> str:
    from_env = os.environ.get(PASSWORD_ENV)
    if from_env:
        return from_env
    first = getpass.getpass("Password: ")
    if first != getpass.getpass("Repeat password: "):
        raise UserError("passwords do not match")
    return first


def _create(args: argparse.Namespace) -> int:
    user = _auth().create_user(args.email, args.name, Role(args.role), _password())
    print(f"Created {user.role.value} {user.email}")
    return 0


def _bootstrap(args: argparse.Namespace) -> int:
    auth = _auth()
    if auth.list_users():
        print("Users already exist; nothing created.")
        return 0
    password = secrets.token_urlsafe(15)
    user = auth.create_user(args.email, args.name, Role.ADMIN, password)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(f"email: {user.email}\npassword: {password}\n", encoding="utf-8")
    out.chmod(0o600)
    print(f"Created admin {user.email}; the generated password is in {out.resolve()}")
    return 0


def _demo_user(_: argparse.Namespace) -> int:
    login = Settings().demo_login
    if login is None:
        print("Demo mode needs VIXION_DEMO=1 plus VIXION_DEMO_LOGIN_EMAIL and VIXION_DEMO_LOGIN_PASSWORD; nothing done.")
        return 0
    user = _auth().ensure_demo_user(*login)
    print(f"Demo reviewer {user.email} is ready (password reset from the environment)")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m app.users", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    create = sub.add_parser("create", help="create a user")
    create.add_argument("--email", required=True)
    create.add_argument("--name", required=True)
    create.add_argument("--role", choices=[r.value for r in Role], default=Role.REVIEWER.value)
    create.set_defaults(run=_create)
    boot = sub.add_parser("bootstrap", help="create a first admin with a random password when no user exists")
    boot.add_argument("--email", default="admin@vixion.local")
    boot.add_argument("--name", default="VIXION Admin")
    boot.add_argument("--out", required=True, help="file that receives the generated credentials (keep it out of git)")
    boot.set_defaults(run=_bootstrap)
    demo = sub.add_parser("demo-user", help="demo mode only: create or refresh the demo reviewer from VIXION_DEMO_LOGIN_* (idempotent)")
    demo.set_defaults(run=_demo_user)
    args = parser.parse_args(argv)
    try:
        return args.run(args)
    except UserError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
