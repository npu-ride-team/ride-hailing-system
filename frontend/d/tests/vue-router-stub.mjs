// Test-only router stub for isolated D tests that do not declare a production router.
const route = { params: {}, query: {}, pathname: '/' };
const router = { replace() {}, push() {}, back() {} };

export const useRoute = () => route;
export const useRouter = () => router;
