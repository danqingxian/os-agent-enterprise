// 用户头像：按角色取固定渐变，无角色时按用户名哈希取稳定且互异的色相
export const ROLE_AVATAR: Record<string, [string, string]> = {
  ADMIN: ["#1677ff", "#4aa5ff"],
  OPERATOR: ["#7c6cf0", "#a78bfa"],
  AUDITOR: ["#20a866", "#4ade80"],
  VIEWER: ["#d98400", "#f5b04c"],
};

export function avatarText(name?: string, username?: string) {
  return String(name || username || "U").trim().charAt(0).toUpperCase();
}

export function avatarGradient(roleCode?: string, username?: string) {
  const role = ROLE_AVATAR[roleCode || ""];
  if (role) return `linear-gradient(135deg, ${role[0]}, ${role[1]})`;
  const s = String(username || "u");
  let h = 0;
  for (let i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) >>> 0;
  const hue = h % 360;
  return `linear-gradient(135deg, hsl(${hue} 70% 50%), hsl(${(hue + 28) % 360} 78% 62%))`;
}
