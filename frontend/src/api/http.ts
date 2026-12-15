import axios from 'axios';
// 统一时间显示格式：ISO(带 T/毫秒) → "YYYY-MM-DD HH:mm:ss"
function fmtTime(v: string): string {
  const m = v.match(/^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}:\d{2})/);
  return m ? `${m[1]} ${m[2]}` : v;
}
function deepFmtTime(v: any): any {
  if (typeof v === 'string') return fmtTime(v);
  if (Array.isArray(v)) { for (let i = 0; i < v.length; i++) v[i] = deepFmtTime(v[i]); return v; }
  if (v && typeof v === 'object') { for (const k of Object.keys(v)) v[k] = deepFmtTime(v[k]); return v; }
  return v;
}
export const http=axios.create({baseURL:'/api/v1',timeout:30000});http.interceptors.request.use(c=>{const t=localStorage.getItem('token');if(t)c.headers.Authorization=`Bearer ${t}`;return c});http.interceptors.response.use(r=>deepFmtTime(r.data),err=>{if(err.response?.status===401||err.response?.status===403){localStorage.clear();window.location.href='/login'}return Promise.reject(err.response?.data||err)});
export function sseUrl(path:string){const t=encodeURIComponent(localStorage.getItem('token')||'');return `/api/v1${path}${path.includes('?')?'&':'?'}token=${t}`}
