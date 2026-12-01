import os
import sys
import soul as cp
from dotenv import load_dotenv
from google import genai
from google.genai import types

load_dotenv()

API_KEY = os.getenv("GEMINI_API_KEY")
if not API_KEY:
    print("Erreur : GEMINI_API_KEY manquante. Vérifie ton fichier .env.")
    sys.exit(1)

MODEL = "gemini-3.5-flash-lite"

PERSONALITY = cp.SOUL.strip()

client = genai.Client(api_key=API_KEY)


def main():
    chat = client.chats.create(
        model=MODEL,
        config=types.GenerateContentConfig(system_instruction=PERSONALITY),
    )
    while True:
        try:
            user_input = input("< ").strip()
        except (EOFError, KeyboardInterrupt):
            print("\nFin de la conversation.")
            break

        if user_input.lower() in ("exit", "quit"):
            print("Fin de la conversation.")
            break
        if not user_input:
            continue

        try:
            response = chat.send_message(user_input)
        except Exception as e:
            print(f"[Erreur API] {e}")
            continue

        print(f"> {response.text}\n")


if __name__ == "__main__":
    main()
