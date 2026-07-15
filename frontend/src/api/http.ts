import axios from 'axios';
export const http=axios.create({baseURL:'/api/v1',timeout:30000});http.interceptors.request.use(c=>{const t=localStorage.getItem('token');if(t)c.headers.Authorization=`Bearer ${t}`;return c});http.interceptors.response.use(r=>r.data,err=>{if(err.response?.status===401||err.response?.status===403){localStorage.clear();window.location.href='/login'}return Promise.reject(err.response?.data||err)});
export function sseUrl(path:string){const t=encodeURIComponent(localStorage.getItem('token')||'');return `/api/v1${path}${path.includes('?')?'&':'?'}token=${t}`}
