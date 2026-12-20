# Put a demo online

This puts Tollgate on a public address with HTTPS, where anyone can try it and nobody but you can change it. It takes about 30 minutes, most of it waiting.

What visitors can and can't do is described in the [design](superpowers/specs/2026-12-20-online-demo-design.md).

## What you need

- A server with Ubuntu 24.04, 2 processors, 4 GB of memory and 64 GB of disk. [Azure for Students](https://azure.microsoft.com/free/students) gives $100 of credit for a year without a card. This size cost about $18 a month plus disk in December 2026, so switch the server off when you don't need it.
- A free Groq or Gemini key. Without one, visitors only get an error. Make a new key for the server, so you can delete it without breaking your own computer.

## 1. Create the server (Azure)

In the [Azure portal](https://portal.azure.com), create a **Virtual machine**:

| Setting | Value |
|---|---|
| Image | Ubuntu Server 24.04 LTS, x64 |
| Size | Standard_B2als_v2 (2 processors, 4 GB) |
| Authentication | SSH public key. Keep the file it downloads private |
| Public inbound ports | HTTP (80), HTTPS (443), SSH (22) |
| OS disk | Standard SSD, 64 GB |

Then, on the machine's page:

1. Open **Networking** and change the source of the SSH rule from *Any* to *My IP address*. Robots try every open SSH port on the internet.
2. Next to **DNS name**, choose a free name, such as `tollgate-yourname`. Your address becomes `tollgate-yourname.centralindia.cloudapp.azure.com`.

## 2. Prepare the server

Connect from your computer:

```powershell
ssh -i path\to\key.pem azureuser@YOUR_ADDRESS
```

On the server, install Docker and get the code:

```bash
sudo apt update && sudo apt install -y docker.io docker-compose-v2 docker-buildx git
sudo usermod -aG docker $USER
```

Add 2 GB of swap, which helps while the image is built:

```bash
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

Type `exit` and connect again, so the Docker permission counts. Then:

```bash
git clone https://github.com/shresthbhargava/tollgate.git && cd tollgate
```

## 3. Settings

```bash
install -m 600 .env.example .env
nano .env
```

| Setting | Value |
|---|---|
| `GROQ_API_KEY`, `GEMINI_API_KEY` | Your keys for this server |
| `ADMIN_SECRET` | What `openssl rand -hex 24` prints. Keep a copy in your password manager. Don't reuse the one from your computer |
| `COMPOSE_FILE` | `docker-compose.yml:docker-compose.online.yml` (remove the `#` in front) |
| `DOMAIN` | Your address from step 1, without `https://` (remove the `#` in front) |

## 4. Start

```bash
docker compose up -d --build
```

The first start downloads about 5 GB. When it finishes, open `https://YOUR_ADDRESS`.

## 5. Check it

- The page opens with a padlock, and the playground answers without signing in.
- **Sign in** with your secret shows **Teams and keys**. In a private window it isn't there.
- From your own computer, the database doesn't answer. This should say `TcpTestSucceeded : False`:

```powershell
Test-NetConnection YOUR_ADDRESS -Port 5432
```

## Looking after it

| To | Run on the server, in `tollgate/` |
|---|---|
| See what is running | `docker compose ps` |
| See problems | `docker compose logs gateway --tail 50` |
| Update | `git pull && docker compose up -d --build` |
| Install security updates | `sudo apt update && sudo apt upgrade -y` |
| Change the secret | Edit `.env`, then `docker compose up -d` |
| Take it offline | `docker compose down`. Your data stays |

To stop paying for the processor and memory, press **Stop** in the Azure portal. Shutting down from inside the server isn't enough. The disk and the public address still cost a little; deleting the resource group ends everything.

The limits for visitors are under `tollgate.demo` in `src/main/resources/application.yml`.

## If something is wrong

| You see | Likely cause |
|---|---|
| A certificate warning, or no page | `DOMAIN` isn't exactly the server's address, or port 80 or 443 is closed. `docker compose logs caddy` says which |
| `Set DOMAIN in .env` | The `#` is still in front of it |
| The gateway restarts again and again | Often an `ADMIN_SECRET` shorter than 24 characters. `docker compose logs gateway` says so |
| "Too many wrong admin secrets" | Someone on your network typed it wrong 10 times. Wait 15 minutes, or use another connection, like your phone's |
| Reworded questions are never recognised | `docker compose ps` should say `healthy` beside `ollama` |
