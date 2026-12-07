import { useEffect, useState } from "react";
import { auth } from "../lib/api";
import type { User } from "../lib/types";

export function useAuth(): User | null {
  const [user, setUser] = useState<User | null>(auth.user());
  useEffect(() => {
    const off = auth.onChange(setUser);
    return () => { off(); };
  }, []);
  return user;
}
